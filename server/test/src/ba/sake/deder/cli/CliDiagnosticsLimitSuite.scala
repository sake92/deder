package ba.sake.deder.cli

import java.util.Optional
import ba.sake.deder.core.{LogLevel, RequestContext, ServerNotification}

class CliDiagnosticsLimitSuite extends munit.FunSuite {

  private def problem(severityOfProblem: xsbti.Severity): xsbti.Problem = new xsbti.Problem {
    override def category(): String = ""
    override def severity(): xsbti.Severity = severityOfProblem
    override def message(): String = "problem"
    override def position(): xsbti.Position = new xsbti.Position {
      override def line(): Optional[Integer] = Optional.empty()
      override def lineContent(): String = ""
      override def offset(): Optional[Integer] = Optional.empty()
      override def pointer(): Optional[Integer] = Optional.empty()
      override def pointerSpace(): Optional[String] = Optional.empty()
      override def sourcePath(): Optional[String] = Optional.empty()
      override def sourceFile(): Optional[java.io.File] = Optional.empty()
    }
  }

  /** How many problems are shown for each module, and the other messages. */
  private def run(logLevel: LogLevel)(notifications: ServerNotification*): (Map[String, Int], Seq[String]) = {
    val messages = scala.collection.mutable.ListBuffer.empty[String]
    val limit = new CliDiagnosticsLimit(
      { case log: CliServerMessage.Log => messages += log.text; case _ => () },
      RequestContext(noColor = true, logLevel = logLevel),
      max = 2
    )
    val shown = notifications.filter(limit.handle).collect { case d: ServerNotification.CompileDiagnostic => d.moduleId }
    (shown.groupMapReduce(identity)(_ => 1)(_ + _), messages.toSeq)
  }

  private def diagnostics(moduleId: String, severity: xsbti.Severity, count: Int) =
    Seq.fill(count)(ServerNotification.CompileDiagnostic(moduleId, problem(severity)))

  test("shows the first errors and warnings of each module, and counts the rest") {
    val (shown, messages) = run(LogLevel.INFO)(
      Seq(ServerNotification.CompileStarted("a", Seq.empty)) ++ diagnostics("a", xsbti.Severity.Warn, 3) ++
        diagnostics("a", xsbti.Severity.Error, 5) ++ diagnostics("b", xsbti.Severity.Error, 2) ++
        Seq(ServerNotification.CompileFailed("a", 5, 3), ServerNotification.CompileFailed("b", 2, 0))*
    )
    assertEquals(shown, Map("a" -> 4, "b" -> 2))
    assertEquals(
      messages,
      Seq(
        "[a] ... and 1 more warning, use `--log-level debug` to see all",
        "[a] ... and 3 more errors, use `--log-level debug` to see all"
      )
    )
  }

  test("counts again in the next compilation") {
    val compilation = diagnostics("a", xsbti.Severity.Warn, 2) ++ Seq(ServerNotification.CompileFinished("a", 0, 2))
    assertEquals(run(LogLevel.INFO)((compilation ++ compilation)*), (Map("a" -> 4), Seq.empty))
  }

  test("limits remembered problems of a compilation that didn't run again") {
    val remembered = Seq.fill(5)(
      ServerNotification.logError("problem", Some("a"), source = Some(ServerNotification.DiagnosticSource))
    ) ++ Seq(ServerNotification.logError("other", Some("a")))
    val limit = new CliDiagnosticsLimit(_ => (), RequestContext(noColor = true), max = 2)
    val shown = remembered.filter(limit.handle).collect { case log: ServerNotification.Log => log.message }
    assertEquals(shown, Seq("problem", "problem", "other"))
  }

  test("debug level shows all") {
    val (shown, messages) = run(LogLevel.DEBUG)(
      diagnostics("a", xsbti.Severity.Error, 5) ++ Seq(ServerNotification.CompileFailed("a", 5, 0))*
    )
    assertEquals((shown, messages), (Map("a" -> 5), Seq.empty))
  }
}
