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
package spy.routing

import org.apache.pekko.http.scaladsl.server.Route
import org.slf4j.LoggerFactory
import spy.ServiceDependencies
import spy.model.{ClientInfo, LocationReceipt, LocationReport}
import spy.tools.{ClientInfoExtractor, DateTimeTools, IpGeolocator, LocationAnalysis, TimeZoneCountries}
import sttp.tapir.*
import sttp.tapir.json.jsoniter.*
import sttp.tapir.model.ServerRequest
import sttp.tapir.server.pekkohttp.PekkoHttpServerInterpreter
import sttp.tapir.docs.openapi.OpenAPIDocsOptions
import sttp.tapir.swagger.bundle.SwaggerInterpreter
import sttp.tapir.generic.auto.*
import java.util.UUID
import scala.concurrent.{ExecutionContext, Future}

case class ServiceInfo(
  instanceUUID: String,
  startedOn: String,
  version: String,
  buildDate: String
)

case class SpyRouting(dependencies: ServiceDependencies) extends Routing with DateTimeTools {
  private val logger                = LoggerFactory.getLogger(getClass)
  implicit val ec: ExecutionContext = ExecutionContext.global

  val apiURL       = dependencies.config.spy.site.apiURL
  val meta         = dependencies.config.spy.metaInfo
  val startedDate  = now()
  val instanceUUID = UUID.randomUUID().toString

  // Logic
  def getServiceInfo: Future[Either[Unit, ServiceInfo]] = Future.successful {
    Right(
      ServiceInfo(
        instanceUUID = instanceUUID,
        startedOn = epochToUTCDateTime(startedDate).toString,
        version = meta.version,
        buildDate = meta.buildDateTime.getOrElse("unknown")
      )
    )
  }

  def getMyIp(request: ServerRequest): Future[Either[Unit, String]] = Future.successful {
    val ipStr = clientInfoExtractor.clientIP(request).getOrElse("unknown")
    logger.info(s"IP returned to client : $ipStr")
    Right(ipStr)
  }

  val clientInfoExtractor = ClientInfoExtractor(
    reverseDnsLookup = dependencies.config.spy.behavior.reverseDnsLookup,
    trustedProxies = dependencies.config.spy.behavior.trustedProxiesList
  )

  val geolocator = IpGeolocator(
    cityDatabase = dependencies.config.spy.behavior.geoipCityDatabase,
    asnDatabase = dependencies.config.spy.behavior.geoipAsnDatabase
  )

  def getMyClient(request: ServerRequest): Future[Either[Unit, ClientInfo]] =
    clientInfoExtractor.extract(request).map { clientInfo =>
      logger.info(s"ClientInfo returned to client : ip=${clientInfo.clientIP.getOrElse("unknown")} userAgent=${clientInfo.userAgent.getOrElse("unknown")}")
      Right(clientInfo)
    }

  // The position is logged at about 1km precision only : enough to see the API at work,
  // without keeping where people precisely are in the journal. Nothing is stored.
  private def coarse(d: Double): String = "%.2f".formatLocal(java.util.Locale.ROOT, d)

  def postMyLocation(request: ServerRequest, report: LocationReport): Future[Either[Unit, LocationReceipt]] = Future.successful {
    val clientIP          = clientInfoExtractor.clientIP(request)
    val acceptLanguage    = request.header("Accept-Language")
    val regionHints       = LocationReceipt.regionHints(report, acceptLanguage)
    val timeZoneCountries = report.timeZone.map(TimeZoneCountries.countries).getOrElse(Set.empty)
    val ipLocation        = clientIP.flatMap(geolocator.locate)
    val webrtcLocations   = report.webrtcAddresses.flatMap(LocationAnalysis.webrtcAddress).distinct.take(10).flatMap(geolocator.locate)
    val ipDistance        = LocationAnalysis.ipDistanceKm(report, ipLocation)
    val warnings          = LocationAnalysis.warnings(report, regionHints, timeZoneCountries, ipLocation, webrtcLocations, ipDistance)
    val position          = for { lat <- report.latitude; lon <- report.longitude } yield s"${coarse(lat)},${coarse(lon)}"
    logger.info(
      s"Location report : ip=${clientIP.getOrElse("unknown")} outcome=${report.outcome.getOrElse("?").take(20)} " +
        s"permission=${report.permission.getOrElse("?").take(20)} position~${position.getOrElse("none")} " +
        s"accuracy=${report.accuracyMeters.map(_.round.toString).getOrElse("-")}m timeZone=${report.timeZone.getOrElse("?").take(64)} " +
        s"locale=${report.locale.getOrElse("?").take(35)} regions=${regionHints.take(10).mkString(",")} " +
        s"webrtc=${report.webrtcAddresses.size} ipCountry=${ipLocation.flatMap(_.countryCode).getOrElse("?")} " +
        s"ipDistance=${ipDistance.map(_.toString).getOrElse("-")}km warnings=${warnings.size}"
    )
    Right(
      LocationReceipt(
        receivedOn = epochToUTCDateTime(now()).toString,
        clientIP = clientIP,
        acceptLanguage = acceptLanguage,
        regionHints = regionHints,
        report = report,
        timeZoneCountries = timeZoneCountries.toList.sorted,
        ipLocation = ipLocation,
        webrtcLocations = webrtcLocations,
        ipDistanceKm = ipDistance,
        warnings = warnings,
        geolocationSource = geolocator.source
      )
    )
  }

  // Endpoints
  val infoEndpoint = endpoint.get
    .in("api" / "info")
    .out(jsonBody[ServiceInfo].description("service instance information"))
    .name("info")
    .description("General information about the service")

  val myipEndpoint = endpoint.get
    .in("api" / "myip")
    .in(extractFromRequest(identity))
    .out(jsonBody[String].description("client IP address, or \"unknown\"").example("203.0.113.42"))
    .name("myip")
    .description(
      "Get my ip address, the same as clientIP in myclient : forwarding headers are only used when sent by a trusted reverse proxy"
    )

  val myclientEndpoint = endpoint.get
    .in("api" / "myclient")
    .in(extractFromRequest(identity))
    .out(jsonBody[ClientInfo].description("everything learnt about the client, absent information is omitted"))
    .name("myclient")
    .description(
      "Get everything which can be learnt about my http client : network & proxies, user agent, client hints, " +
        "content negotiation preferences, fetch metadata, privacy signals, tracing, TLS, CDN geo hints and all received headers " +
        "(sensitive header values are redacted). Absent information is not rendered."
    )

  val mylocationEndpoint = endpoint.post
    .in("api" / "mylocation")
    .in(extractFromRequest(identity))
    .in(jsonBody[LocationReport].description("what the browser revealed, see the /locate page"))
    .out(jsonBody[LocationReceipt].description("the received report, with the client IP seen by the server"))
    .name("mylocation")
    .description(
      "Report what a web page learnt about the browser location : geolocation permission state, position when the " +
        "user allowed it, time zone, languages and WebRTC addresses. Used by the /locate page. Nothing is stored, " +
        "the position is only logged rounded to about 1km."
    )

  // Routes
  val infoRoute       = PekkoHttpServerInterpreter().toRoute(infoEndpoint.serverLogic(_ => getServiceInfo))
  val myipRoute       = PekkoHttpServerInterpreter().toRoute(myipEndpoint.serverLogic(getMyIp))
  val myclientRoute   = PekkoHttpServerInterpreter().toRoute(myclientEndpoint.serverLogic(getMyClient))
  val mylocationRoute = PekkoHttpServerInterpreter().toRoute(mylocationEndpoint.serverLogic(postMyLocation.tupled))

  val endpoints = List(infoEndpoint, myipEndpoint, myclientEndpoint, mylocationEndpoint)

  // no input of these endpoints can fail to decode : no generic "400 Invalid value" response in the documentation
  private val docsOptions = OpenAPIDocsOptions.default.copy(defaultDecodeFailureOutput = _ => None)

  val swaggerEndpoints = SwaggerInterpreter(openAPIInterpreterOptions = docsOptions)
    .fromEndpoints[Future](endpoints, "spy service", meta.version)
  val swaggerRoute     = PekkoHttpServerInterpreter().toRoute(swaggerEndpoints)

  override def routes: Route = {
    import org.apache.pekko.http.scaladsl.server.Directives.concat
    concat(infoRoute, myipRoute, myclientRoute, mylocationRoute, swaggerRoute)
  }
}
