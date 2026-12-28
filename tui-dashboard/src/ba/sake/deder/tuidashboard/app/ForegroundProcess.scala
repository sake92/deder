package ba.sake.deder.tuidashboard.app

import java.util.concurrent.atomic.AtomicBoolean
import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.control.NonFatal
import sun.misc.Signal
import ba.sake.deder.tuidashboard.model.{ProcessCommand, ProcessResult}

/** Runs processes attached to the terminal, while the dashboard is not using it. */
object ForegroundProcess {

  /** Runs the commands one after another, up to the first one that fails.
    *
    * Ctrl+C reaches every process in the terminal's foreground group: it is left to the running process, this JVM
    * ignores it. The Deder client that started the dashboard does the same.
    */
  def runAll(commands: Seq[ProcessCommand]): ProcessResult = {
    val interrupted = AtomicBoolean(false)
    // a handler, not SignalHandler.SIG_IGN: the process would inherit an ignored signal
    val previousHandler = Signal.handle(Signal("INT"), _ => interrupted.set(true))
    val terminalSettings = stty("-g")
    try
      commands.foldLeft[ProcessResult](ProcessResult.Exited(0)) {
        case (ProcessResult.Exited(0), command) if !interrupted.get => run(command, interrupted)
        case (result, _)                                            => result
      }
    finally {
      // the process may have been killed before it could clean up
      terminalSettings.foreach(stty(_))
      System.out.print("\u001b[?25h\u001b[0m")
      System.out.flush()
      Signal.handle(Signal("INT"), previousHandler)
    }
  }

  /** Waits for Enter, so the output can be read before the dashboard clears the screen. */
  def waitForEnter(): Unit = {
    while System.in.available() > 0 do System.in.read() // typed for the process, which is gone
    var c = System.in.read()
    while c != '\n' && c != '\r' && c != -1 do c = System.in.read()
  }

  private def run(command: ProcessCommand, interrupted: AtomicBoolean): ProcessResult =
    try {
      val builder = ProcessBuilder(command.command.asJava).inheritIO()
      builder.environment().putAll(command.env.asJava)
      val process = builder.start()
      val killOnExit = Thread(() => {
        process.descendants().forEach(p => p.destroy())
        process.destroy()
      })
      Runtime.getRuntime.addShutdownHook(killOnExit)
      val exitCode =
        try process.waitFor()
        finally Try(Runtime.getRuntime.removeShutdownHook(killOnExit))
      // a process can also handle Ctrl+C and go on, e.g. a REPL
      if interrupted.get && exitCode != 0 then ProcessResult.Interrupted else ProcessResult.Exited(exitCode)
    } catch {
      case NonFatal(e) => ProcessResult.NotStarted(e.getMessage)
    }

  /** Runs stty on the terminal, None if there is no stty (Windows) or no terminal. */
  def stty(args: String): Option[String] =
    Try {
      val process = ProcessBuilder("sh", "-c", s"stty $args < /dev/tty 2>/dev/null").start()
      val output = String(process.getInputStream.readAllBytes()).trim
      if process.waitFor() == 0 then Some(output).filter(_.nonEmpty) else None
    }.toOption.flatten
}
