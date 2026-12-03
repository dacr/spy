/*
 * Copyright 2020-2022 David Crosson
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package spy

import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.scalatest.matchers._
import org.scalatest.wordspec._
import org.apache.pekko.http.scaladsl.model.{AttributeKeys, HttpEntity, RemoteAddress}
import java.net.InetAddress
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout
import scala.concurrent.duration.DurationInt
import spy.model.{ClientInfo, IpLocation, LocationReceipt, LocationReport, PrivacySignals, UserAgentDetails}
import spy.tools.{IpGeolocator, LocationAnalysis, LocationLog, TimeZoneCountries}
import spy.routing.Health
import spy.tools.JsonImplicits

class ServiceTest extends AnyWordSpec with should.Matchers with ScalatestRouteTest with JsonImplicits {

  implicit val routeTestTimeout: RouteTestTimeout = RouteTestTimeout(10.seconds) // reverse DNS lookups may take time

  val routes = ServiceRoutes(ServiceDependencies.defaults).routes

  def peer(ip: String, port: Int = 40000) = AttributeKeys.remoteAddress -> RemoteAddress(InetAddress.getByName(ip), Some(port))
  val localProxy                          = peer("127.0.0.1", 60036)

  "Web Echo Service" should {
    "Respond OK when pinged" in {
      Get("/health") ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[Health] shouldBe Health(true, "alive")
      }
    }
    "Be able to return a static asset" in {
      Get("/txt/LICENSE-2.0.txt") ~> routes ~> check {
        responseAs[String] should include regex "Apache License"
      }
      Get("/txt/TERMS-OF-SERVICE.txt") ~> routes ~> check {
        responseAs[String] should include regex "WARRANTY"
      }
    }
    "Be able to return an embedded webjar asset" in {
      Get("/assets/jquery/jquery.js") ~> routes ~> check {
        responseAs[String] should include regex "jQuery JavaScript Library"
      }
    }
    "Respond 404, not 500, for an unknown webjar" in {
      Get("/assets/js/app.js") ~> org.apache.pekko.http.scaladsl.server.Route.seal(routes) ~> check {
        status.intValue shouldBe 404
      }
    }
    "Keep a user agent which is not RFC 9110 compliant" in {
      val ua = "Mozilla/5.0 (Macintosh) Chrome/131.0.0.0 Safari/537.36; compatible; OAI-SearchBot/1.4; +https://openai.com/searchbot"
      Get("/api/myclient").withHeaders(org.apache.pekko.http.scaladsl.model.headers.RawHeader("User-Agent", ua)) ~> routes ~> check {
        responseAs[String] should include("OAI-SearchBot")
      }
    }
    "Respond a counters related home page content" in {
      info("The first content page can be slow because of templates runtime compilation")
      Get() ~> routes ~> check {
        responseAs[String] should include regex "SPY"
      }
    }
    "Respond to info request" in {
      Get("/api/info") ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[spy.routing.ServiceInfo].version should not be empty
      }
    }
    "Respond to myip request" in {
      Get("/api/myip") ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[String] shouldBe "unknown" // Since no headers provided
      }
    }
    "Return the same IP from myip as from myclient, not fooled by forged forwarding headers" in {
      Get("/api/myip")
        .withHeaders(RawHeader("X-Forwarded-For", "8.8.8.8, 203.0.113.50"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[String] shouldBe "203.0.113.50"
      }
      Get("/api/myip")
        .withHeaders(RawHeader("X-Forwarded-For", "8.8.8.8"))
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getByName("198.51.100.9"), Some(40000))) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[String] shouldBe "198.51.100.9"
      }
    }
    "Serve an OpenAPI documentation with the service version, field descriptions and no generic 400 response" in {
      Get("/docs/docs.yaml") ~> routes ~> check {
        val yaml = responseAs[String]
        yaml should include(s"version: ${ServiceDependencies.defaults.config.spy.metaInfo.version}")
        yaml should not include "1.1.0"
        yaml should not include "Invalid value"
        yaml should include("clientSideChain")
        yaml should include("description: trusted proxies between clientIP and the TCP peer")
      }
    }
    "Build site URLs without double slashes" in {
      val site = SiteConfig(prefix = Some("/spy/"), url = "https://spy.example.com/")
      site.baseURL shouldBe "https://spy.example.com/spy"
      site.swaggerUserInterfaceURL shouldBe "https://spy.example.com/spy/docs"
      SiteConfig(prefix = Some(""), url = "https://spy.example.com/").swaggerUserInterfaceURL shouldBe "https://spy.example.com/docs"
    }
    "Respond to myclient request without any information" in {
      Get("/api/myclient") ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.clientIP shouldBe None
        info.userAgent shouldBe None
        info.request.method shouldBe "GET"
        info.request.path shouldBe "/api/myclient"
      }
    }
    "Respond to myclient request with an exhaustive set of information" in {
      val request = Get("/api/myclient?a=1&a=2&b=x")
        .withHeaders(
          RawHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.2478.80"),
          RawHeader("Forwarded", "for=\"[2001:db8:cafe::17]:4711\";proto=https;host=example.com, for=192.0.2.60"),
          RawHeader("X-Forwarded-For", "203.0.113.195, 70.41.3.18, 150.172.238.178"),
          RawHeader("Via", "1.1 proxy-a, 1.1 proxy-b"),
          RawHeader("Accept-Language", "fr-FR,fr;q=0.9,en-US;q=0.8,en;q=0.7"),
          RawHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"),
          RawHeader("Sec-CH-UA", "\"Chromium\";v=\"124\", \"Microsoft Edge\";v=\"124\", \"Not-A.Brand\";v=\"99\""),
          RawHeader("Sec-CH-UA-Mobile", "?0"),
          RawHeader("Sec-CH-UA-Platform", "\"Windows\""),
          RawHeader("Sec-Fetch-Site", "none"),
          RawHeader("Sec-Fetch-User", "?1"),
          RawHeader("DNT", "1"),
          RawHeader("Sec-GPC", "1"),
          RawHeader("CF-IPCountry", "FR"),
          RawHeader("CF-IPCity", "Paris"),
          RawHeader("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"),
          RawHeader("Authorization", "Bearer super-secret-token"),
          RawHeader("Cookie", "session=very-secret; theme=dark")
        )
        .addAttribute(localProxy._1, localProxy._2)
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val raw  = response.entity.asInstanceOf[HttpEntity.Strict].data.utf8String
        raw should not include "super-secret-token"
        raw should not include "very-secret"
        val info = responseAs[ClientInfo]
        // right-most untrusted element of the chain, the left part being only claimed
        info.clientIP shouldBe Some("192.0.2.60")
        info.clientIPSource shouldBe Some("Forwarded")
        info.proxy.clientSideChain shouldBe List("[2001:db8:cafe::17]:4711")
        info.proxy.trustedPeer shouldBe true
        info.clientIPDetails.map(_.documentation) shouldBe Some(true)
        info.clientIPDetails.map(_.publiclyRoutable) shouldBe Some(false)
        info.proxy.behindProxy shouldBe true
        info.proxy.forwarded.size shouldBe 2
        info.proxy.xForwardedFor shouldBe List("203.0.113.195", "70.41.3.18", "150.172.238.178")
        info.proxy.via shouldBe List("1.1 proxy-a", "1.1 proxy-b")
        info.proxy.hopsCount shouldBe Some(3)
        info.preferences.preferredLanguage shouldBe Some("fr-FR")
        info.preferences.mediaTypes.last.value shouldBe "*/*"
        info.clientHints.brands.map(_.name) should contain("Microsoft Edge")
        info.clientHints.mobile shouldBe Some(false)
        info.clientHints.platform shouldBe Some("Windows")
        info.fetchMetadata.user shouldBe Some(true)
        info.privacy shouldBe PrivacySignals(Some(true), Some(true))
        info.geo.map(_.source) shouldBe Some("cloudflare")
        info.geo.flatMap(_.city) shouldBe Some("Paris")
        info.tracing.traceparent shouldBe defined
        info.authorizationScheme shouldBe Some("Bearer")
        info.cookieNames shouldBe List("session", "theme")
        info.request.query shouldBe Map("a" -> List("1", "2"), "b" -> List("x"))
        info.userAgentDetails.flatMap(_.browser) shouldBe Some("Edge")
        info.userAgentDetails.flatMap(_.os) shouldBe Some("Windows")
        info.userAgentDetails.flatMap(_.deviceType) shouldBe Some("desktop")
      }
    }
    "Describe the client connection and request as seen by the client when behind a reverse proxy" in {
      val clientIP = "2a01:cb08:84cd:200:6d5f:2f36:d9c8:2b0b"
      val request  = Get("http://spy.code-examples.org/api/myclient?x=1")
        .withHeaders(
          RawHeader("X-Real-Ip", clientIP),
          RawHeader("X-Forwarded-For", clientIP),
          RawHeader("X-Forwarded-Proto", "https"),
          RawHeader("X-Forwarded-Host", "spy.code-examples.org"),
          RawHeader("X-Forwarded-Server", "thorgal")
        )
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getLoopbackAddress, Some(60036)))
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.connection.viaReverseProxy shouldBe true
        info.connection.remoteAddress shouldBe Some("2a01:cb08:84cd:200:6d5f:2f36:d9c8:2b0b")
        info.connection.remoteAddressDetails.map(_.publiclyRoutable) shouldBe Some(true)
        info.connection.remotePort shouldBe None // not provided by this proxy
        info.connection.secure shouldBe Some(true)
        info.connection.protocol shouldBe None
        info.request.url shouldBe "https://spy.code-examples.org/api/myclient?x=1"
        info.request.scheme shouldBe Some("https")
        info.request.port shouldBe Some(443)
        info.proxy.peerAddress shouldBe Some("127.0.0.1")
        info.proxy.peerPort shouldBe Some(60036)
        info.proxy.peerAddressDetails.map(_.loopback) shouldBe Some(true)
        info.proxy.peerProtocol shouldBe Some("HTTP/1.1")
        info.proxy.peerSecure shouldBe Some(false)
        info.proxy.upstreamUrl shouldBe Some("http://spy.code-examples.org:80/api/myclient?x=1")
      }
    }
    "Use RFC 7239 Forwarded client port, host and the forwarded prefix" in {
      val request = Get("http://10.0.0.5:8080/api/myclient")
        .withHeaders(
          RawHeader("Forwarded", "for=\"[2001:db8::42]:51234\";proto=https;host=\"example.com:8443\""),
          RawHeader("X-Forwarded-Prefix", "/spy")
        )
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getByName("10.0.0.1"), Some(40000)))
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.connection.remoteAddress shouldBe Some("2001:db8:0:0:0:0:0:42")
        info.connection.remotePort shouldBe Some(51234)
        info.request.url shouldBe "https://example.com:8443/spy/api/myclient"
        info.request.path shouldBe "/spy/api/myclient"
        info.proxy.peerAddress shouldBe Some("10.0.0.1")
      }
    }
    "Report the client TLS session and HTTP version forwarded by a nginx reverse proxy" in {
      val clientCertPem =
        """-----BEGIN CERTIFICATE-----
          |MIIBczCCARmgAwIBAgIIOvMaa7YbX74wCgYIKoZIzj0EAwMwLjESMBAGA1UEChMJ
          |U3B5IFRlc3RzMRgwFgYDVQQDEw9zcHktdGVzdC1jbGllbnQwHhcNMjYxMTE5MDgw
          |NDAyWhcNMzYxMTE2MDgwNDAyWjAuMRIwEAYDVQQKEwlTcHkgVGVzdHMxGDAWBgNV
          |BAMTD3NweS10ZXN0LWNsaWVudDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABCgo
          |VmZgmABW16SB2xwca8G0/rZ0FDaOyRvXgFDP9hBdyowTZJt+qSrXdfNFzTGYucdU
          |53Mc1sn8A7ek9OZEXG6jITAfMB0GA1UdDgQWBBRFdCGhtRUeLuDo3SpAXH4W6lWo
          |czAKBggqhkjOPQQDAwNIADBFAiBk/W7GPKX+Vl7uXigcckEdnmw+cNnwqRsrOA2c
          |ZQTyiwIhANye4VMiVw6R4vs3YclLoVj1LhmqByFnEoYiVPYYyeyM
          |-----END CERTIFICATE-----
          |""".stripMargin
      val request       = Get("http://spy.code-examples.org/api/myclient")
        .withHeaders(
          RawHeader("X-Forwarded-For", "203.0.113.7"),
          RawHeader("X-Forwarded-Proto", "https"),
          RawHeader("X-Forwarded-Http-Version", "HTTP/2.0"),
          RawHeader("X-SSL-Protocol", "TLSv1.3"),
          RawHeader("X-SSL-Cipher", "TLS_AES_256_GCM_SHA384"),
          RawHeader("X-SSL-Server-Name", "spy.code-examples.org"),
          RawHeader("X-SSL-Session-Reused", "."),
          RawHeader("X-SSL-ALPN", "h2"),
          RawHeader("X-SSL-Curve", "X25519MLKEM768"),
          RawHeader("X-SSL-Client-Ciphers", "TLS_AES_128_GCM_SHA256:TLS_CHACHA20_POLY1305_SHA256:0x00ff"),
          RawHeader("X-SSL-Client-Curves", "X25519:prime256v1:secp384r1"),
          RawHeader("X-SSL-Client-Verify", "SUCCESS"),
          RawHeader("X-SSL-Client-Cert", java.net.URLEncoder.encode(clientCertPem, "UTF-8"))
        )
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getLoopbackAddress, Some(60036)))
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.connection.protocol shouldBe Some("HTTP/2.0")
        info.connection.secure shouldBe Some(true)
        val tls  = info.tls.get
        tls.source shouldBe "reverse-proxy"
        tls.protocol shouldBe Some("TLSv1.3")
        tls.cipherSuite shouldBe Some("TLS_AES_256_GCM_SHA384")
        tls.serverNames shouldBe List("spy.code-examples.org")
        tls.sessionReused shouldBe Some(false)
        tls.alpn shouldBe Some("h2")
        tls.curve shouldBe Some("X25519MLKEM768")
        tls.clientCiphers shouldBe List("TLS_AES_128_GCM_SHA256", "TLS_CHACHA20_POLY1305_SHA256", "0x00ff")
        tls.clientCurves shouldBe List("X25519", "prime256v1", "secp384r1")
        tls.clientCertificateVerify shouldBe Some("SUCCESS")
        tls.peerPrincipal shouldBe Some("CN=spy-test-client,O=Spy Tests")
        val cert = tls.peerCertificates.head
        cert.serialNumber shouldBe Some("3af31a6bb61b5fbe")
        cert.publicKeyAlgorithm shouldBe Some("EC")
        cert.fingerprintSha1 shouldBe defined
      }
    }
    "Use client certificate DN headers when the certificate itself is not forwarded" in {
      val request = Get("/api/myclient")
        .withHeaders(
          RawHeader("X-Real-IP", "203.0.113.8"),
          RawHeader("X-SSL-Protocol", "TLSv1.2"),
          RawHeader("X-SSL-Client-S-DN", "CN=alice,O=Example"),
          RawHeader("X-SSL-Client-I-DN", "CN=Example CA"),
          RawHeader("X-SSL-Client-Serial", "01AB")
        )
        .addAttribute(localProxy._1, localProxy._2)
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val tls = responseAs[ClientInfo].tls.get
        tls.peerPrincipal shouldBe Some("CN=alice,O=Example")
        tls.peerCertificates.map(c => (c.issuer, c.serialNumber)) shouldBe List((Some("CN=Example CA"), Some("01AB")))
      }
    }
    "Accept the header names used by the thorgal nginx configuration" in {
      val request = Get("http://spy.code-examples.org/api/myclient")
        .withHeaders(
          RawHeader("X-Real-IP", "203.0.113.9"),
          RawHeader("X-Forwarded-For", "203.0.113.9"),
          RawHeader("X-Forwarded-Proto", "https"),
          RawHeader("X-Forwarded-Host", "spy.code-examples.org"),
          RawHeader("X-Forwarded-Server", "thorgal"),
          RawHeader("X-Real-Port", "51000"),
          RawHeader("X-Client-HTTP-Version", "HTTP/2.0"),
          RawHeader("X-Client-TLS-Protocol", "TLSv1.3"),
          RawHeader("X-Client-TLS-Cipher", "TLS_AES_128_GCM_SHA256"),
          RawHeader("X-Client-TLS-SNI", "spy.code-examples.org"),
          RawHeader("X-SSL-Session-Reused", "r"),
          RawHeader("X-SSL-ALPN", "h2")
        )
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getLoopbackAddress, Some(60036)))
      request ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.connection.remoteAddress shouldBe Some("203.0.113.9")
        info.connection.remotePort shouldBe Some(51000)
        info.connection.protocol shouldBe Some("HTTP/2.0")
        info.request.url shouldBe "https://spy.code-examples.org/api/myclient"
        info.tls.map(t => (t.source, t.protocol, t.cipherSuite, t.serverNames, t.sessionReused, t.alpn)) shouldBe
          Some(("reverse-proxy", Some("TLSv1.3"), Some("TLS_AES_128_GCM_SHA256"), List("spy.code-examples.org"), Some(true), Some("h2")))
        info.proxy.peerAddress shouldBe Some("127.0.0.1")
        info.proxy.peerProtocol shouldBe Some("HTTP/1.1")
      }
    }
    "Ignore TLS headers when not behind a proxy" in {
      Get("/api/myclient").withHeaders(RawHeader("X-SSL-Protocol", "TLSv1.3")) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        responseAs[ClientInfo].tls shouldBe None
      }
    }
    "Keep the TCP peer as the client connection when not behind a proxy" in {
      Get("/api/myclient").addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getByName("192.168.1.20"), Some(50000))) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.connection.viaReverseProxy shouldBe false
        info.connection.remoteAddress shouldBe Some("192.168.1.20")
        info.connection.remotePort shouldBe Some(50000)
        info.connection.protocol shouldBe Some("HTTP/1.1")
        info.proxy.behindProxy shouldBe false
        info.proxy.peerAddress shouldBe None
      }
    }
    "Not be fooled by a forged X-Forwarded-For appended to by the reverse proxy" in {
      Get("/api/myclient")
        .withHeaders(RawHeader("X-Forwarded-For", "8.8.8.8, 203.0.113.50"), RawHeader("X-Real-IP", "203.0.113.50"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.clientIP shouldBe Some("203.0.113.50")
        info.clientIPSource shouldBe Some("X-Forwarded-For")
        info.proxy.clientSideChain shouldBe List("8.8.8.8")
        info.proxy.trustedChain shouldBe Nil
      }
    }
    "Keep the proxy chain of a client using its own HTTP proxy" in {
      Get("/api/myclient")
        .withHeaders(RawHeader("X-Forwarded-For", "192.168.1.15, 198.51.100.7"), RawHeader("Via", "1.1 squid"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.clientIP shouldBe Some("198.51.100.7")
        info.proxy.clientSideChain shouldBe List("192.168.1.15")
        info.proxy.xForwardedFor shouldBe List("192.168.1.15", "198.51.100.7")
        info.proxy.via shouldBe List("1.1 squid")
      }
    }
    "Skip every trusted proxy of the chain" in {
      Get("/api/myclient")
        .withHeaders(RawHeader("X-Forwarded-For", "203.0.113.1, 10.0.0.2"))
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getByName("10.0.0.3"), Some(40000))) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.clientIP shouldBe Some("203.0.113.1")
        info.proxy.trustedChain shouldBe List("10.0.0.2")
        info.proxy.peerAddress shouldBe Some("10.0.0.3")
      }
    }
    "Ignore forwarding headers sent by an untrusted peer" in {
      Get("/api/myclient")
        .withHeaders(RawHeader("X-Forwarded-For", "8.8.8.8"), RawHeader("X-Real-IP", "8.8.4.4"), RawHeader("X-SSL-Protocol", "TLSv1.3"))
        .addAttribute(AttributeKeys.remoteAddress, RemoteAddress(InetAddress.getByName("198.51.100.9"), Some(40000))) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.clientIP shouldBe Some("198.51.100.9")
        info.clientIPSource shouldBe Some("connection")
        info.connection.viaReverseProxy shouldBe false
        info.tls shouldBe None
        info.proxy.trustedPeer shouldBe false
        info.proxy.behindProxy shouldBe true
        info.proxy.clientSideChain shouldBe List("8.8.8.8")
      }
    }
    "Accept custom trusted proxies networks" in {
      val extractor = spy.tools.ClientInfoExtractor(reverseDnsLookup = false, trustedProxies = List("203.0.113.0/24", "2001:db8::1"))
      extractor.isTrustedProxy(InetAddress.getByName("203.0.113.77")) shouldBe true
      extractor.isTrustedProxy(InetAddress.getByName("::ffff:203.0.113.77")) shouldBe true
      extractor.isTrustedProxy(InetAddress.getByName("2001:db8::1")) shouldBe true
      extractor.isTrustedProxy(InetAddress.getByName("2001:db8::2")) shouldBe false
      extractor.isTrustedProxy(InetAddress.getByName("127.0.0.1")) shouldBe false
    }
    "Detect command line clients" in {
      Get("/api/myclient")
        .withHeaders(RawHeader("User-Agent", "curl/8.11.1"), RawHeader("X-Real-IP", "10.1.2.3"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
        val info = responseAs[ClientInfo]
        info.userAgentDetails shouldBe Some(UserAgentDetails(Some("curl"), Some("8.11.1"), None, None, None, Some("cli"), false))
        info.clientIP shouldBe Some("10.1.2.3")
        info.clientIPSource shouldBe Some("X-Real-IP")
        info.clientIPDetails.map(_.privateRange) shouldBe Some(true)
      }
    }
    "Serve the location test page, without restricting geolocation by default" in {
      Get("/locate") ~> routes ~> check {
        responseAs[String] should include("Locate me")
        responseAs[String] should include("/js/locate.js")
        header("Permissions-Policy") shouldBe None
      }
      Get("/js/locate.js") ~> routes ~> check {
        responseAs[String] should include("getCurrentPosition")
      }
    }
    "Serve the location test page with geolocation forbidden on demand" in {
      Get("/locate?policy=deny") ~> routes ~> check {
        header("Permissions-Policy").map(_.value) shouldBe Some("geolocation=()")
        responseAs[String] should include("must refuse")
      }
    }
    "Echo a location report with the client IP seen by the server" in {
      import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
      val report = LocationReport(
        permission = Some("granted"),
        outcome = Some("position"),
        latitude = Some(48.8584),
        longitude = Some(2.2945),
        accuracyMeters = Some(12.5),
        timeZone = Some("Europe/Paris"),
        languages = List("fr-FR", "en"),
        locale = Some("fr-BE"),
        keyboardLayout = Some("azerty"),
        voices = List("fr-FR", "de-DE", "en-US")
      )
      Post("/api/mylocation", report)
        .withHeaders(RawHeader("X-Real-IP", "10.1.2.3"), RawHeader("Accept-Language", "fr-CA,fr;q=0.9,en;q=0.8"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        val receipt = responseAs[LocationReceipt]
        receipt.report shouldBe report
        receipt.clientIP shouldBe Some("10.1.2.3")
        receipt.acceptLanguage shouldBe Some("fr-CA,fr;q=0.9,en;q=0.8")
        receipt.regionHints shouldBe List("FR", "BE", "CA") // voices are not hints
      }
    }
    "Find the countries of time zones" in {
      TimeZoneCountries.countries("Europe/Paris") should contain allOf ("FR", "MC")
      TimeZoneCountries.countries("Europe/Luxembourg") shouldBe Set("LU")
      TimeZoneCountries.countries("America/New_York") shouldBe Set("US")
      TimeZoneCountries.countries("Etc/UTC") shouldBe empty
    }
    "Spot inconsistencies between the time zone, the languages, WebRTC, the position and the IP location" in {
      val paris    = IpLocation("86.0.0.1", Some("FR"), Some("France"), latitude = Some(48.85), longitude = Some(2.35), asNumber = Some(3215), asOrganization = Some("Orange"))
      val vpn      = IpLocation("185.0.0.1", Some("NL"), Some("Netherlands"), latitude = Some(52.37), longitude = Some(4.89), asNumber = Some(9009), asOrganization = Some("M247"))
      val parisV6  = paris.copy(ip = "2a01::1")
      val report   = LocationReport(timeZone = Some("Europe/Paris"), latitude = Some(48.85), longitude = Some(2.35))
      val tzFrance = TimeZoneCountries.countries("Europe/Paris")
      // consistent : nothing to say, and the IPv6 address of the same network is not a VPN
      LocationAnalysis.warnings(report, List("FR"), tzFrance, Some(paris), List(parisV6), Some(0)) shouldBe empty
      // behind a VPN
      val distance = LocationAnalysis.ipDistanceKm(report, Some(vpn))
      distance.get shouldBe 430L +- 10L
      val warnings = LocationAnalysis.warnings(report, List("FR"), tzFrance, Some(vpn), List(paris), distance)
      warnings should have size 4
      warnings.mkString should (include("time zone") and include("language settings") and include("WebRTC") and include("km away"))
      LocationAnalysis.webrtcAddress("[2a01:cb08::1] (public, as seen by the STUN server)") shouldBe Some("[2a01:cb08::1]")
      LocationAnalysis.webrtcAddress("297c9edf.local (mDNS name hiding a local address)") shouldBe None
    }
    "Locate IP addresses, when the IP geolocation databases are available" in {
      val behavior = ServiceDependencies.defaults.config.spy.behavior
      assume(behavior.geoipCityDatabase.isDefined, "SPY_GEOIP_CITY_DATABASE not set (nix develop sets it)")
      val geolocator = IpGeolocator(behavior.geoipCityDatabase, behavior.geoipAsnDatabase)
      val google     = geolocator.locate("8.8.8.8").get
      google.countryCode shouldBe Some("US")
      google.asOrganization.get should include("Google")
      geolocator.locate("[2001:4860:4860::8888]").flatMap(_.asOrganization).get should include("Google")
      geolocator.locate("10.1.2.3") shouldBe None
      geolocator.locate("localhost") shouldBe None // never resolved
      geolocator.source.get should include("DBIP")
    }
    "Warn about a report inconsistent with the IP location" in {
      assume(ServiceDependencies.defaults.config.spy.behavior.geoipCityDatabase.isDefined, "no IP geolocation database")
      import com.github.pjfanning.pekkohttpjsoniterscala.JsoniterScalaSupport.*
      Post("/api/mylocation", LocationReport(timeZone = Some("Europe/Paris"), languages = List("fr-FR")))
        .withHeaders(RawHeader("X-Real-IP", "8.8.8.8"))
        .addAttribute(localProxy._1, localProxy._2) ~> routes ~> check {
        val receipt = responseAs[LocationReceipt]
        receipt.ipLocation.flatMap(_.countryCode) shouldBe Some("US")
        receipt.timeZoneCountries should contain("FR")
        receipt.warnings should have size 2
      }
    }
    "Log everything about a location report on one line, position rounded, nothing forged" in {
      val report  = LocationReport(
        outcome = Some("position"),
        latitude = Some(48.858412),
        longitude = Some(2.294513),
        timeZone = Some("Europe/Paris\nFAKE log line"),
        languages = List("fr-FR"),
        keyboardLayout = Some("azerty"),
        webrtcAddresses = List("86.0.0.1 public", "abc.local mDNS")
      )
      val receipt = LocationReceipt(
        receivedOn = "now",
        clientIP = Some("185.0.0.1"),
        acceptLanguage = Some("fr-FR"),
        regionHints = List("FR"),
        report = report,
        ipLocation = Some(IpLocation("185.0.0.1", Some("NL"), city = Some("Amsterdam"), asNumber = Some(9009), asOrganization = Some("M247"))),
        warnings = List("first", "second")
      )
      val line    = LocationLog.describe(receipt, Some("Mozilla/5.0\r\nforged"))
      line should not include "\n"
      line should not include "\r"
      line should include("position~=[48.86,2.29]")
      line should not include "48.8584"
      line should include("ipLocation=[Amsterdam/NL (M247 AS9009)]")
      line should include("keyboard=[azerty]")
      line should include("webrtc=[86.0.0.1]")
      line should include("warnings(2)=[first | second]")
      line should include("userAgent=[Mozilla/5.0  forged]")
    }
    "Find the region of language tags" in {
      LocationReceipt.regionOf("fr-FR") shouldBe Some("FR")
      LocationReceipt.regionOf("en_us") shouldBe Some("US")
      LocationReceipt.regionOf("zh-Hant-TW") shouldBe Some("TW")
      LocationReceipt.regionOf("es-419") shouldBe Some("419")
      LocationReceipt.regionOf("de-CH-u-ca-gregory") shouldBe Some("CH")
      LocationReceipt.regionOf("fr") shouldBe None
      LocationReceipt.regionOf("zh-Hans") shouldBe None
      LocationReceipt.acceptLanguageTags("fr-CA,fr;q=0.9, en;q=0.8") shouldBe List("fr-CA", "fr", "en")
    }
  }
}
