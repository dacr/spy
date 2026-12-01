package spy.routing

import org.apache.pekko.http.scaladsl.model.HttpCharsets.*
import org.apache.pekko.http.scaladsl.model.{HttpEntity, HttpResponse}
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.http.scaladsl.model.MediaTypes.`text/html`
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.Route
import spy.ServiceDependencies
import spy.templates.html.{HomeTemplate, LocateTemplate}

import scala.concurrent.ExecutionContextExecutor

case class HomeContext(
  context: PageContext
)

case class HomeRouting(dependencies: ServiceDependencies) extends Routing {
  override def routes: Route = home ~ locate

  val site            = dependencies.config.spy.site
  val pageContext     = PageContext(dependencies.config.spy)
  val homeContext     = HomeContext(context = pageContext)
  val homeContent     = HomeTemplate.render(homeContext).toString()
  val homeContentType = `text/html` withCharset `UTF-8`
  val locateContent   = LocateTemplate.render(homeContext, false).toString()
  val locateDenied    = LocateTemplate.render(homeContext, true).toString()

  // Sent with ?policy=deny : the browser must then refuse the Geolocation API, whatever the user allowed before
  val denyGeolocation = RawHeader("Permissions-Policy", "geolocation=()")

  implicit val ec: ExecutionContextExecutor = scala.concurrent.ExecutionContext.global

  def home: Route = pathEndOrSingleSlash {
    get {
      complete {
        HttpResponse(entity = HttpEntity(homeContentType, homeContent), headers = noClientCacheHeaders)
      }
    }
  }

  def locate: Route = path("locate") {
    get {
      parameter("policy".optional) { policy =>
        val denied = policy.contains("deny")
        complete {
          HttpResponse(
            entity = HttpEntity(homeContentType, if (denied) locateDenied else locateContent),
            headers = if (denied) denyGeolocation :: noClientCacheHeaders else noClientCacheHeaders
          )
        }
      }
    }
  }
}
