package ba.sake.deder.project

import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.JsonRW
import ba.sake.deder.WildcardUtils
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*

/** Runs tasks by name, the same way `deder exec` does, for server-side callers such as the Tooling Protocol. */
class TaskInvoker(projectState: DederProjectState) extends StrictLogging {

  /** Validates an invocation like `deder exec` does: the modules that run `taskName` for the module selectors (empty
    * means all modules), or an error message.
    */
  def resolveInvocation(taskName: String, moduleIds: Seq[String]): Either[String, Seq[String]] = {
    // ── 1. Read project state ──
    val projectStateData = projectState.readState(useLastGood = false) match {
      case Left(err) =>
        return Left(s"Project state is not available: $err")
      case Right(s) => s
    }

    // ── 2. Resolve module IDs (empty → all modules; wildcards via WildcardUtils) ──
    val allModuleIds = projectStateData.tasksResolver.allModules.map(_.id)
    val resolvedModules = if moduleIds.isEmpty then allModuleIds
    else WildcardUtils.getMatchesOrRecommendations(allModuleIds, moduleIds) match {
      case Left(recommended) =>
        val msg = if recommended.isEmpty then
          s"No modules found for selectors: ${moduleIds.mkString(", ")}"
        else
          s"No modules found for selectors: ${moduleIds.mkString(", ")} — did you mean: ${recommended.mkString(", ")}?"
        return Left(msg)
      case Right(ids) => ids
    }

    // ── 3. Validate task name (mirrors executeCLI) ──
    val relevantTasks = projectStateData.executionPlanner.getTaskInstances(resolvedModules, taskName) match {
      case Left(recommended) =>
        val msg = if recommended.isEmpty then
          s"No '$taskName' tasks found"
        else
          s"No '$taskName' tasks found — did you mean: ${recommended.mkString(", ")}?"
        return Left(msg)
      case Right(values) => values
    }

    // ── 4. Singleton check (mirrors executeCLI) ──
    if relevantTasks.exists(_._2.task.singleton) && relevantTasks.length > 1 then
      return Left(s"Task '$taskName' is singleton — cannot execute on ${relevantTasks.length} modules at once")

    Right(relevantTasks.map(_._1))
  }

  /** Runs a validated invocation (see [[resolveInvocation]]) as request `requestId`. Blocking. */
  def runInvocation(
      requestId: String,
      caller: CallerType,
      taskName: String,
      resolvedModuleIds: Seq[String],
      args: Seq[String],
      onNotification: ServerNotification => Unit
  ): TaskInvokeResult = {
    val logger = ServerNotificationsLogger(onNotification)

    // ── 5. Execute ──
    val execStartNanos = System.nanoTime()
    val results =
      try
        projectState.executeTasks(
          requestId, caller, resolvedModuleIds, taskName, args,
          watch = false, logger, useLastGood = false, requirePlugins = true)
      catch {
        case NonFatal(e) => return TaskInvokeResult(Nil, None, Some(Option(e.getMessage).getOrElse(e.toString)))
      }

    // ── 6. Map results → outcomes ──
    val outcomes = TaskInvokeOutcome.fromResults(results)

    // ── 7. Render cross-module plaintext summary (same as CLI output) ──
    val totalDuration = java.time.Duration.ofNanos(System.nanoTime() - execStartNanos)
    val renderedSummary = if results.nonEmpty then {
      val successes = results.collect { case s: TaskExecResult.Success => s }
      val failures = results.collect {
        case f: TaskExecResult.Failure => ModuleFailure(f.taskInstance.moduleId, f.error, None)
        case s: TaskExecResult.Skipped =>
          ModuleFailure(s.taskInstance.moduleId,
            TaskExecResult.skipReason(s.because),
            Option.when(s.because.taskInstance.moduleId != s.taskInstance.moduleId)(s.because.taskInstance.moduleId),
            cancelled = s.because.cancelled)
        case c: TaskExecResult.Cancelled => ModuleFailure(c.taskInstance.moduleId, c.message, None, cancelled = true)
      }
      // also when every module failed
      val task = results.head.taskInstance.task
      val moduleResults = successes.sortBy(_.taskInstance.moduleId).map(r => r.taskInstance.moduleId -> r.value)
      try {
        val summary = task.summarizeValueUnsafe(moduleResults, failures, totalDuration)
        given PlainTextWritable[Any] = task.summarizable.plainTextW.asInstanceOf[PlainTextWritable[Any]]
        Some(OutputFormat.render[Any](summary, OutputFormat.PlainText)(
          using task.summarizable.jsonRW.asInstanceOf[JsonRW[Any]],
          task.summarizable.plainTextW.asInstanceOf[PlainTextWritable[Any]],
          task.summarizable.dotW.asInstanceOf[DotWritable[Any]],
          task.summarizable.mermaidW.asInstanceOf[MermaidWritable[Any]]
        ))
      } catch {
        case NonFatal(e) => // e.g. a plugin's summarizer that doesn't expect zero successful results
          this.logger.warn(s"Failed to summarize results of task '${task.name}'", e)
          None
      }
    } else None

    renderedSummary.foreach(projectState.internals.recordSummary(requestId, _))
    TaskInvokeResult(outcomes, renderedSummary, error = None)
  }
}
