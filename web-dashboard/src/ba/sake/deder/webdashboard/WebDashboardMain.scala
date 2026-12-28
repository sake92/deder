package ba.sake.deder.webdashboard

import java.nio.file.Path
import ba.sake.deder.tooling.client.DederToolingClient
import ba.sake.deder.webdashboard.dtp.SocketDederServer
import ba.sake.deder.webdashboard.server.*

/** Settings of the web dashboard, from its command line flags. */
@mainargs.main(name = "deder tool webui", doc = "Serves the Deder web dashboard")
case class DashboardConfig(
    @mainargs.arg(doc = "Interface to listen on")
    host: String = "127.0.0.1",
    @mainargs.arg(doc = "Port to listen on")
    port: Int = 9292,
    @mainargs.arg(name = "refresh-ms", doc = "Auto-refresh interval of the pages, in milliseconds")
    statsRefreshIntervalMs: Int = 1000,
    @mainargs.arg(name = "tasks-max-concurrent", doc = "Tasks run from the dashboard at the same time")
    tasksMaxConcurrent: Int = 3,
    @mainargs.arg(name = "tasks-max-history", doc = "Task runs kept in the Tasks page")
    tasksMaxHistory: Int = 200,
    @mainargs.arg(doc = "Tooling Protocol socket of the Deder server")
    socket: String = ".deder/server-tooling.sock"
)

object DashboardConfig {
  private val parser = mainargs.ParserForClass[DashboardConfig]

  /** Parses the flags, or describes what is wrong with them. */
  def parse(args: Seq[String]): Either[String, DashboardConfig] =
    parser.constructEither(args)

  /** Parses the flags, or prints the usage and exits. */
  def parseOrExit(args: Seq[String]): DashboardConfig =
    parser.constructOrExit(args)
}

/** `deder tool webui`: serves the web dashboard, reading the Deder server over the Deder Tooling Protocol. It runs in the
  * project root, where the server listens on `.deder/server-tooling.sock`.
  */
@main def WebDashboardMain(args: String*): Unit = {
  val config = DashboardConfig.parseOrExit(args)
  // the HTTP server logs with scribe, in ANSI colors by default
  if sys.env.get("NO_COLOR").exists(_.nonEmpty) || System.console() == null then
    scribe.output.format.OutputFormat.default = scribe.output.format.ASCIIOutputFormat
  val client = DederToolingClient(Path.of(config.socket))
  val server = SocketDederServer(client)
  val projectRoot = server.serverInfo.projectRoot
  val dashboardService = DashboardService(server)
  val executionLog = TaskExecutionLog(config.tasksMaxHistory)
  val taskRunner = TaskRunner(server, executionLog, config.tasksMaxConcurrent)
  val apiRoutes = ApiRoutes(dashboardService, server, executionLog, taskRunner, projectRoot)
  val htmlRoutes = HtmlRoutes(config, dashboardService, server, executionLog, taskRunner, projectRoot)
  val dashboard = DashboardServer(config, apiRoutes, htmlRoutes)
  try dashboard.start()
  catch {
    case e: java.net.BindException =>
      System.err.println(s"Cannot listen on ${config.host}:${config.port} (${e.getMessage}), pick another one with --port")
      sys.exit(1)
  }
  // on CTRL+C, and when the server stops
  sys.addShutdownHook(taskRunner.close())
  println(s"Deder web dashboard: http://${config.host}:${config.port}")
  // the dashboard is useless without the server, and nobody would stop it otherwise
  client.onServerExit { () =>
    println("Deder server stopped, stopping the web dashboard.")
    dashboard.stop()
    sys.exit(0)
  }
}
