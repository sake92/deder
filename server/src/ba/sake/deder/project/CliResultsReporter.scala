package ba.sake.deder.project

import java.time.Duration
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.JsonRW
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.testing.TestResultsSummary

/** Shows the results of a CLI request: the errors, and the cross-module summary in the requested output format. */
class CliResultsReporter(internals: DederProjectInternalsImpl) extends StrictLogging {

  /** Returns false if the summary says that the request failed, even when all tasks succeeded. */
  def report(
      results: Seq[TaskExecResult],
      ctx: RequestContext,
      totalDuration: Duration,
      serverNotificationsLogger: ServerNotificationsLogger
  ): Boolean = if results.isEmpty then true else {
    val successes = results.collect { case s: TaskExecResult.Success => s }
    // Root causes of skipped tasks are often not targets themselves (e.g. app.compilerJars when running compile),
    // so their errors would otherwise never be shown. Report each distinct error once.
    val reportedTaskIds = results.collect { case f: TaskExecResult.Failure => f.taskInstance.id }.toSet
    results
      .collect { case s: TaskExecResult.Skipped => s.because }
      .distinctBy(_.taskInstance.id)
      .filterNot(root =>
        reportedTaskIds.contains(root.taskInstance.id) || root.reportedByTask
      )
      .groupBy(_.error)
      .toSeq
      .sortBy(_._2.head.taskInstance.id)
      .foreach { (error, roots) =>
        val taskIds = roots.map(_.taskInstance.id).sorted.mkString(", ")
        serverNotificationsLogger.add(
          ServerNotification.logError(s"$taskIds failed: $error", source = Some("server-cli"))
        )
      }
    val failures = results.collect {
      case f: TaskExecResult.Failure =>
        serverNotificationsLogger.add(
          ServerNotification.logError(s"${f.taskInstance.moduleId}: ${f.error}", source = Some("server-cli"))
        )
        ModuleFailure(f.taskInstance.moduleId, f.error, None)
      case s: TaskExecResult.Skipped =>
        serverNotificationsLogger.add(
          ServerNotification.logError(
            s"${s.taskInstance.moduleId} skipped — ${s.because.taskInstance.id} " +
              (if s.because.cancelled then "was cancelled" else "failed"),
            source = Some("server-cli")
          )
        )
        val rootModuleId = s.because.taskInstance.moduleId
        // an upstream task of the same module failed: the module itself failed, it wasn't skipped because of another
        val causedBy = Option.when(rootModuleId != s.taskInstance.moduleId)(rootModuleId)
        ModuleFailure(s.taskInstance.moduleId, s.because.error, causedBy, cancelled = s.because.cancelled)
      case c: TaskExecResult.Cancelled =>
        serverNotificationsLogger.add(
          ServerNotification.logError(s"${c.taskInstance.moduleId}: ${c.message}", source = Some("server-cli"))
        )
        ModuleFailure(c.taskInstance.moduleId, c.message, None, cancelled = true)
    }
    // generate cross-module summary, also when every module failed (tools parsing e.g. JSON output need one)
    val task = results.head.taskInstance.task
    // Upstream modules whose own run of this task was unsuccessful (e.g. compile errors) caused the targets to be
    // skipped: include their results, so the summary shows them as failed and counts their errors.
    val targetModuleIds = results.map(_.taskInstance.moduleId).toSet
    val upstreamUnsuccessful = results
      .collect { case s: TaskExecResult.Skipped => s.because }
      .filter(root => root.taskInstance.task.name == task.name && !targetModuleIds.contains(root.taskInstance.moduleId))
      .distinctBy(_.taskInstance.moduleId)
      .flatMap(root => root.unsuccessfulValue.map(root.taskInstance.moduleId -> _))
    val moduleResults =
      (successes.map(r => r.taskInstance.moduleId -> r.value) ++ upstreamUnsuccessful).sortBy(_._1)
    // Render cross-module summary in the chosen output format
    val summaryOpt =
      try Some(task.summarizeValueUnsafe(moduleResults, failures, totalDuration))
      catch {
        case NonFatal(e) => // e.g. a plugin's summarizer that doesn't expect zero successful results
          logger.warn(s"Failed to summarize results of task '${task.name}'", e)
          None
      }
    summaryOpt.foreach { summary =>
      given JsonRW[Any] = task.summarizable.jsonRW.asInstanceOf[JsonRW[Any]]
      given PlainTextWritable[Any] = task.summarizable.plainTextW.asInstanceOf[PlainTextWritable[Any]]
      given MermaidWritable[Any] = task.summarizable.mermaidW.asInstanceOf[MermaidWritable[Any]]
      given DotWritable[Any] = task.summarizable.dotW.asInstanceOf[DotWritable[Any]]
      val rendered = OutputFormat.render[Any](summary, ctx.outputFormat)
      serverNotificationsLogger.add(ServerNotification.Output(rendered))
      val plainText =
        if ctx.outputFormat == OutputFormat.PlainText then rendered
        else OutputFormat.render[Any](summary, OutputFormat.PlainText)
      internals.recordSummary(ctx.requestId, plainText)
    }
    summaryOpt.forall {
      case s: TestResultsSummary => s.success // e.g. test selectors matched nothing
      case _                     => true
    }
  }
}
