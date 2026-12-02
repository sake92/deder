package ba.sake.deder.zinc

import java.util.Optional
import ba.sake.deder.{ServerNotification, ServerNotificationsLogger}
import xsbti.{Problem, Position, Severity as XSeverity}

class DederZincReporterSuite extends munit.FunSuite {

  private val noPos: Position = new Position {
    override def line(): Optional[Integer] = Optional.empty()
    override def lineContent(): String = ""
    override def offset(): Optional[Integer] = Optional.empty()
    override def pointer(): Optional[Integer] = Optional.empty()
    override def pointerSpace(): Optional[String] = Optional.empty()
    override def sourcePath(): Optional[String] = Optional.empty()
    override def sourceFile(): Optional[java.io.File] = Optional.empty()
  }

  private val noopLogger: xsbti.Logger = new xsbti.Logger {
    override def error(msg: java.util.function.Supplier[String]): Unit = ()
    override def warn(msg: java.util.function.Supplier[String]): Unit = ()
    override def info(msg: java.util.function.Supplier[String]): Unit = ()
    override def debug(msg: java.util.function.Supplier[String]): Unit = ()
    override def trace(exception: java.util.function.Supplier[Throwable]): Unit = ()
  }

  private def problem(sev: XSeverity): Problem = new Problem {
    override def category(): String = ""
    override def severity(): XSeverity = sev
    override def message(): String = "msg"
    override def position(): Position = noPos
  }

  private def summaryAfter(problems: XSeverity*): Seq[ServerNotification] = {
    val notifications = Seq.newBuilder[ServerNotification]
    val reporter = DederZincReporter("mod", ServerNotificationsLogger(n => notifications += n), noopLogger)
    problems.foreach(sev => reporter.log(problem(sev)))
    reporter.printSummary()
    notifications.result().filter {
      case _: ServerNotification.CompileFinished | _: ServerNotification.CompileFailed => true
      case _                                                                            => false
    }
  }

  test("printSummary reports CompileFailed when there are errors") {
    assertEquals(summaryAfter(XSeverity.Error, XSeverity.Warn), Seq(ServerNotification.CompileFailed("mod", 1, 1)))
  }

  test("printSummary reports CompileFinished when there are only warnings") {
    assertEquals(summaryAfter(XSeverity.Warn), Seq(ServerNotification.CompileFinished("mod", 0, 1)))
    assertEquals(summaryAfter(), Seq(ServerNotification.CompileFinished("mod", 0, 0)))
  }
}
