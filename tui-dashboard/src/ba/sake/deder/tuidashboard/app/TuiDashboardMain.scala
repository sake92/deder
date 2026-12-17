package ba.sake.deder.tuidashboard.app

import layoutz.Key
import ba.sake.deder.tuidashboard.model.DederApi

/** Settings of the TUI dashboard, from its command line flags. */
@mainargs.main(name = "deder tool tui", doc = "Shows the Deder TUI dashboard")
case class TuiConfig(
    @mainargs.arg(doc = "Tooling Protocol socket of the Deder server")
    socket: String = ".deder/server-tooling.sock",
    @mainargs.arg(name = "poll-ms", doc = "Interval between data fetches, in milliseconds")
    pollMs: Int = 1000
)

object TuiConfig {
  private val parser = mainargs.ParserForClass[TuiConfig]

  /** Parses the flags, or describes what is wrong with them. */
  def parse(args: Seq[String]): Either[String, TuiConfig] =
    parser.constructEither(args)

  /** Parses the flags, or prints the usage and exits. */
  def parseOrExit(args: Seq[String]): TuiConfig =
    parser.constructOrExit(args)
}

@main def TuiDashboardMain(args: String*): Unit = {
  // `deder tool tui` runs in the project root, where the server listens on .deder/server-tooling.sock
  val config = TuiConfig.parseOrExit(args)

  // Safety net: if the JVM is killed by an external signal (e.g. Ctrl+C / SIGINT)
  // before the app can run its normal cleanup, restore the terminal to a sane state
  // so the user's shell does not hang or appear frozen.
  Runtime.getRuntime.addShutdownHook(Thread(() => {
    System.out.print("\u001b[?25h") // show cursor (if hidden)
    System.out.print("\u001b[0m")  // reset all SGR attributes
    System.out.flush()
  }))

  val api = DederApi(java.nio.file.Path.of(config.socket))
  // the dashboard is useless without the server, and nobody would stop it otherwise.
  // Quit through the app (not sys.exit) so the terminal is restored
  val serverStopped = java.util.concurrent.atomic.AtomicBoolean(false)
  api.onServerExit(() => serverStopped.set(true))
  DashboardApp(api, config.socket, config.pollMs, () => serverStopped.get).run(
    tickIntervalMs = 100,
    renderIntervalMs = 50,
    clearOnStart = true,
    clearOnExit = true,
    quitKey = Key.Ctrl('c')
  )
  if serverStopped.get then println("Deder server stopped, exiting the TUI dashboard.")
}
