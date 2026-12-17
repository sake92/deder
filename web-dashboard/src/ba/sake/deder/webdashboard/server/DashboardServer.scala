package ba.sake.deder.webdashboard.server

import ba.sake.sharaf.*, ba.sake.sharaf.potateh.*
import ba.sake.sharaf.handlers.ClasspathResourcesHandler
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
    server = Some(PotatehSharafServer(routes, config.host, config.port, notFoundHandler = staticFiles))
    server.foreach(_.start())
  }

  def stop(): Unit = {
    server.foreach(_.stop())
  }
}
