package ba.sake.deder.tasks

import ba.sake.deder.core.*
import ba.sake.deder.testing.DederTestResults

enum TaskExecResult:
  /** The target task instance this result is for (every case has one). */
  def taskInstance: TaskInstance

  case Success(taskInstance: TaskInstance, value: Any, changed: Boolean, fromCache: Boolean)
  /** @param reportedByTask true when the task already reported the details itself (e.g. compile diagnostics, test
    *                       reports), so the CLI must not print `error` again
    * @param unsuccessfulValue the task's own result when it ran but was unsuccessful (e.g. a CompileResult with
    *                          errors), so summaries can include upstream modules whose failure skipped the targets
    * @param cancelled the task was cancelled; such a Failure stands for a [[Cancelled]] result when it skips
    *                  downstream tasks
    */
  case Failure(
      taskInstance: TaskInstance,
      error: String,
      reportedByTask: Boolean = false,
      unsuccessfulValue: Option[Any] = None,
      cancelled: Boolean = false
  )
  case Skipped(taskInstance: TaskInstance, because: Failure)
  case Cancelled(taskInstance: TaskInstance, message: String)

object TaskExecResult:
  /** Error of a Failure synthesized for a task that ran but returned an unsuccessful result (e.g. compile errors).
    * Its details were already reported by the task itself (e.g. diagnostics).
    */
  val UnsuccessfulResultError = "result was unsuccessful"

  /** Why a task was skipped, e.g. "skipped — core.compile failed: ..." or "skipped — core.compile was cancelled". */
  def skipReason(because: Failure): String =
    if because.cancelled then s"skipped — ${because.taskInstance.id} was cancelled"
    else s"skipped — ${because.taskInstance.id} failed: ${because.error}"

  private val MaxListedProblems = 10

  /** Error for a task that ran but returned an unsuccessful result, describing what went wrong
    * (e.g. the compile errors or failed tests), so tools reading `--format json` failures can show it.
    */
  def unsuccessfulResultError(value: Any): String = value match {
    case c: CompileResult =>
      val errorWord = if c.errors == 1 then "error" else "errors"
      listed(s"compilation failed with ${c.errors} $errorWord", compileErrorLines(c))
    case t: DederTestResults =>
      val counts = Seq(
        Option.when(t.failed > 0)(s"${t.failed} failed"),
        Option.when(t.errors > 0)(s"${t.errors} errored")
      ).flatten.mkString(", ")
      listed(s"tests failed ($counts of ${t.total})", t.failedTestNames)
    case _ => UnsuccessfulResultError
  }

  /** Plain-text (no ANSI colors) `file:line:col: message` lines of the compile errors. */
  def compileErrorLines(c: CompileResult): Seq[String] =
    c.diagnostics.flatMap(_.formatted(CompileSeverity.Error)).map(fansi.Str(_).plainText)

  private def listed(header: String, items: Seq[String]): String =
    if items.isEmpty then header
    else {
      // indent continuation lines of multi-line items (e.g. "Found: ...\nRequired: ...")
      val shown = items.take(MaxListedProblems).map(i => s"  ${i.replace("\n", "\n    ")}")
      val more = Option.when(items.size > MaxListedProblems)(s"  ... and ${items.size - MaxListedProblems} more")
      (Seq(s"$header:") ++ shown ++ more).mkString("\n")
    }
