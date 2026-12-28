package ba.sake.deder.tuidashboard.app

import layoutz.{Key, SttyTerminal}
import ba.sake.deder.tuidashboard.model.{DederApi, ProcessResult}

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
  val terminalSettings = ForegroundProcess.stty("-g")
  Runtime.getRuntime.addShutdownHook(Thread(() => {
    terminalSettings.foreach(ForegroundProcess.stty(_)) // leave raw mode
    System.out.print("\u001b[?25h") // show cursor (if hidden)
    System.out.print("\u001b[0m")  // reset all SGR attributes
    System.out.flush()
  }))

  val api = DederApi(java.nio.file.Path.of(config.socket))
  // the dashboard is useless without the server, and nobody would stop it otherwise.
  // Quit through the app (not sys.exit) so the terminal is restored
  val serverStopped = java.util.concurrent.atomic.AtomicBoolean(false)
  api.onServerExit(() => serverStopped.set(true))

  /** Shows the dashboard until it quits. Returns what to run in the terminal before showing it again, if anything. */
  def showDashboard(initialState: Option[DashboardState]): Option[HandOff] = {
    val app = DashboardApp(api, config.socket, config.pollMs, () => serverStopped.get, initialState,
      () => ForegroundProcess.stty("size").flatMap(ScreenSize.parse))
    app.run(
      tickIntervalMs = 100,
      renderIntervalMs = 50,
      clearOnStart = true,
      clearOnExit = true,
      quitKey = Key.Ctrl('c'),
      terminal = SttyTerminal.create().toOption.map(ReleasableTerminal(_))
    )
    app.handOff
  }

  var handOff = showDashboard(None)
  while handOff.isDefined do {
    val HandOff(run, state) = handOff.get
    println(s"Running ${run.taskName} (${run.moduleIds.mkString(", ")}), Ctrl+C to stop\n")
    val result = ForegroundProcess.runAll(api.processes(run.execId))
    api.processesFinished(run.execId, result)
    val outcome = result match {
      case ProcessResult.Exited(code)      => s"Exited with code $code"
      case ProcessResult.Interrupted       => "Stopped"
      case ProcessResult.NotStarted(error) => s"Could not start: $error"
    }
    print(s"\n$outcome, press Enter to return to the dashboard")
    System.out.flush()
    ForegroundProcess.waitForEnter()
    handOff = showDashboard(Some(state))
  }
  if serverStopped.get then println("Deder server stopped, exiting the TUI dashboard.")
}
