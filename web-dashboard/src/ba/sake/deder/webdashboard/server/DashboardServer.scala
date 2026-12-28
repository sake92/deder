package ba.sake.deder.webdashboard.server

import ba.sake.sharaf.*, ba.sake.sharaf.potateh.*
import ba.sake.sharaf.handlers.ClasspathResourcesHandler
import ba.sake.sharaf.exceptions.ExceptionMapper
import ba.sake.deder.tooling.client.DederToolingException
import ba.sake.deder.webdashboard.DashboardConfig

class DashboardServer(
    config: DashboardConfig,
    apiRoutes: ApiRoutes,
    htmlRoutes: HtmlRoutes
) {
  private var server: Option[PotatehSharafServer] = None

  private val routes = Routes.merge(Seq(apiRoutes.routes, htmlRoutes.routes))

  def start(): Unit = {
    // JS/CSS from resources/public, for paths no route matches
    val staticFiles = ClasspathResourcesHandler("public", SharafHandler.DefaultNotFoundHandler)
    val handler = SharafHandler.exceptions(
      SameOriginHandler(SharafHandler.routes(routes, staticFiles)),
      DashboardServer.exceptionMapper
    )
    server = Some(PotatehSharafServer(handler, config.host, config.port))
    server.foreach(_.start())
  }

  def stop(): Unit = {
    server.foreach(_.stop())
  }
}

object DashboardServer {

  /** The Deder server is unreachable, e.g. for the few seconds between `deder shutdown` and its process exiting (the
    * dashboard stops itself then): a short 503 instead of a 500 with a logged stack trace.
    */
  val exceptionMapper: ExceptionMapper = {
    case e: DederToolingException =>
      Response.withStatus(sttp.model.StatusCode.ServiceUnavailable).withBody(s"Deder server unavailable: ${e.getMessage}")
    case e if ExceptionMapper.default.isDefinedAt(e) => ExceptionMapper.default(e)
  }
}
