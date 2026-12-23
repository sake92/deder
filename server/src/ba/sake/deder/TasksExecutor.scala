package ba.sake.deder

import java.util.concurrent.{Callable, ConcurrentHashMap, ExecutionException, ExecutorService, TimeUnit}
import java.util.concurrent.ConcurrentLinkedQueue
import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.Using
import org.jgrapht.graph.{DefaultEdge, SimpleDirectedGraph}
import com.typesafe.scalalogging.StrictLogging
import ox.{supervised, forkUser}
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.DederModule
import ba.sake.deder.deps.DependencyResolver
import io.opentelemetry.api.trace.StatusCode
import ba.sake.deder.TaskCancelledException
import ba.sake.deder.testing.DederTestResults

class TasksExecutor(
    projectConfig: DederProject,
    modulesGraph: SimpleDirectedGraph[DederModule, DefaultEdge],
    tasksGraph: SimpleDirectedGraph[TaskInstance, DefaultEdge],
    dependencyResolver: DependencyResolver,
    internals: DederProjectInternalsImpl,
    // called after each task that ran, with its error if it failed (not when cancelled or skipped)
    onTaskFinished: (TaskInstance, Option[Throwable]) => Unit = (_, _) => ()
) extends StrictLogging {

  private case class ExecutionOutcome(result: TaskExecResult, taskResult: Option[TaskResult[?]], duration: Duration)

  private def isTargetTask(ti: TaskInstance, taskName: String, moduleIds: Seq[String]): Boolean =
    ti.task.name == taskName && moduleIds.contains(ti.moduleId)

  def execute(
      requestId: String,
      stages: Seq[Seq[TaskInstance]],
      moduleIds: Seq[String],
      taskName: String,
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger
  ): TasksExecutor.Results = {
    val taskResults = scala.collection.mutable.Map.empty[String, TaskResult[?]]
    val targetDurations = scala.collection.mutable.Map.empty[String, Duration]
    val moduleFailures = scala.collection.mutable.Map.empty[String, TaskExecResult.Failure]
    val targetResults = Seq.newBuilder[TaskExecResult]

    val allCompleted = scala.collection.mutable.ArrayBuffer.empty[String]
    val allFailed = scala.collection.mutable.ArrayBuffer.empty[String]
    val allSkipped = scala.collection.mutable.ArrayBuffer.empty[String]

    def propagateModuleFailure(failedModuleId: String, cause: TaskExecResult.Failure): Unit = {
      val visited = scala.collection.mutable.Set.empty[String]
      def dfs(moduleId: String): Unit = {
        if visited.contains(moduleId) then return
        visited += moduleId
        modulesGraph.vertexSet().asScala.find(_.id == moduleId).foreach { mod =>
          modulesGraph.incomingEdgesOf(mod).asScala.foreach { edge =>
            val dependent = modulesGraph.getEdgeSource(edge)
            // keep the root failure (task + error) so dependents can report what actually went wrong
            moduleFailures.getOrElseUpdate(dependent.id, cause)
            dfs(dependent.id)
          }
        }
      }
      dfs(failedModuleId)
    }

    for (taskInstances, stageIndex) <- stages.zipWithIndex do {
      val stageSpan = OTEL.TRACER.spanBuilder(s"Stage $stageIndex").startSpan()
      try {
        Using.resource(stageSpan.makeCurrent()) { _ =>
          val (skipped, executable) = taskInstances.partition(ti => moduleFailures.contains(ti.moduleId))

          skipped.foreach { ti =>
            if isTargetTask(ti, taskName, moduleIds) then
              targetResults += TaskExecResult.Skipped(ti, moduleFailures(ti.moduleId))
          }

          // Report stage start
          internals.updateStageProgress(requestId, TaskStageProgress(
            currentStage = stageIndex + 1,
            totalStages = stages.size,
            completed = allCompleted.toSeq,
            failed = allFailed.toSeq,
            skipped = allSkipped.toSeq,
            running = executable.map(_.id),
            pending = if stageIndex + 1 < stages.size then stages(stageIndex + 1).map(_.id) else Seq.empty
          ))

          val outcomes: Seq[ExecutionOutcome] = supervised {
            val taskResultsSnapshot = taskResults.toMap
            executable.map { ti =>
              forkUser {
                executeSingleTask(ti, projectConfig, taskResultsSnapshot, args, watch, serverNotificationsLogger, dependencyResolver, requestId)
              }
            }.map(_.join())
          }

          outcomes.foreach { oc =>
            if isTargetTask(oc.result.taskInstance, taskName, moduleIds) then
              targetDurations(oc.result.taskInstance.id) = oc.duration
            oc.result match {
              case s: TaskExecResult.Success =>
                oc.taskResult.foreach(tr => taskResults += (s.taskInstance.id -> tr))
                if !s.taskInstance.task.isResultSuccessfulUnsafe(s.value) then
                  // Task produced an unsuccessful result (e.g. compile with errors).
                  // Mark module as failed so downstream tasks get skipped, but keep
                  // the Success in targetResults so the task's own summary still works.
                  val f: TaskExecResult.Failure = TaskExecResult.Failure(
                    s.taskInstance,
                    TaskExecResult.unsuccessfulResultError(s.value),
                    reportedByTask = true,
                    unsuccessfulValue = Some(s.value)
                  )
                  moduleFailures.getOrElseUpdate(s.taskInstance.moduleId, f)
                  propagateModuleFailure(s.taskInstance.moduleId, f)
                if isTargetTask(s.taskInstance, taskName, moduleIds) then targetResults += s
              case f: TaskExecResult.Failure =>
                moduleFailures.getOrElseUpdate(f.taskInstance.moduleId, f)
                propagateModuleFailure(f.taskInstance.moduleId, f)
                if isTargetTask(f.taskInstance, taskName, moduleIds) then targetResults += f
              case c: TaskExecResult.Cancelled =>
                val f: TaskExecResult.Failure = TaskExecResult.Failure(c.taskInstance, c.message, cancelled = true)
                moduleFailures.getOrElseUpdate(c.taskInstance.moduleId, f)
                propagateModuleFailure(c.taskInstance.moduleId, f)
                if isTargetTask(c.taskInstance, taskName, moduleIds) then targetResults += c
              case _: TaskExecResult.Skipped =>
            }
          }

          // Update progress accumulators
          outcomes.foreach { oc =>
            oc.result match
              case s: TaskExecResult.Success => allCompleted += s.taskInstance.id
              case f: TaskExecResult.Failure => allFailed += f.taskInstance.id
              case c: TaskExecResult.Cancelled => allFailed += c.taskInstance.id
              case _ =>
          }
          allSkipped ++= skipped.map(_.id)
          
          // Report stage-end progress
          val nextStagePending = if stageIndex + 1 < stages.size then stages(stageIndex + 1).map(_.id) else Seq.empty
          internals.updateStageProgress(requestId, TaskStageProgress(
            currentStage = stageIndex + 1,
            totalStages = stages.size,
            completed = allCompleted.toSeq,
            failed = allFailed.toSeq,
            skipped = allSkipped.toSeq,
            running = Seq.empty,
            pending = nextStagePending
          ))
        }
      } catch {
        case NonFatal(e) =>
          stageSpan.recordException(e)
          stageSpan.setStatus(StatusCode.ERROR)
          throw e
      } finally stageSpan.end()
    }

    TasksExecutor.Results(targetResults.result(), targetDurations.toMap)
  }

  private def executeSingleTask(
      ti: TaskInstance,
      projectConfig: DederProject,
      taskResults: Map[String, TaskResult[?]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolver,
      requestId: String
  ): ExecutionOutcome = {
    val taskStartNanos = System.nanoTime()
    val taskSpan = OTEL.TRACER.spanBuilder(ti.id).startSpan()

    try {
      DederGlobals.runningTaskThreads
        .computeIfAbsent(requestId, _ => new ConcurrentLinkedQueue[Thread]())
        .add(Thread.currentThread())

      Using.resource(taskSpan.makeCurrent()) { scope =>
        val allTaskDeps = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq
        val depResults = allTaskDeps.flatMap { depEdge =>
          val d = tasksGraph.getEdgeTarget(depEdge)
          val depRes = taskResults(d.id)
          Option.when(d.module == ti.module)(depRes)
        }
        val transitiveResults = getTransitiveResults(ti, taskResults, allTaskDeps)
        val dependentModulesTree = dependentModulesTreeFor(ti.module)
        val (taskRes, changed, fromCache) = ti.task.executeUnsafe(
          projectConfig, ti.module, depResults, transitiveResults, dependentModulesTree,
          args, watch, serverNotificationsLogger, dependencyResolver
        )
        // If the request was cancelled, clean up and throw so the task is
        // recorded as Cancelled rather than Success or Failure.
        val token = DederGlobals.cancellationTokens.get(requestId)
        if token != null && token.get() then {
          ti.task.cleanupAfterCancellation(ti.module)
          throw TaskCancelledException(s"Task '${ti.task.name}' on module '${ti.moduleId}' was cancelled")
        }
        val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
        val isUnsuccessful = !ti.task.isResultSuccessfulUnsafe(taskRes.value)
        val errMsg = if isUnsuccessful then Some(TaskExecResult.UnsuccessfulResultError) else None
        internals.recordTaskExecution(ti.task.name, taskDuration, fromCache, errorMessage = errMsg)
        notifyTaskFinished(ti, None)
        ExecutionOutcome(TaskExecResult.Success(ti, taskRes.value, changed, fromCache), Some(taskRes), taskDuration)
      }
    } catch {
      case _: InterruptedException =>
        val token = DederGlobals.cancellationTokens.get(requestId)
        if token != null && token.get() then {
          ti.task.cleanupAfterCancellation(ti.module)
          val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
          val msg = s"Task '${ti.task.name}' on module '${ti.moduleId}' was cancelled"
          logger.info(msg)
          internals.recordTaskExecution(ti.task.name, taskDuration, cacheHit = false, errorMessage = Some(msg))
          taskSpan.setStatus(StatusCode.ERROR)
          return ExecutionOutcome(TaskExecResult.Cancelled(ti, msg), None, taskDuration)
        }
        val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
        val msg = "Task thread was interrupted unexpectedly"
        internals.recordTaskExecution(ti.task.name, taskDuration, cacheHit = false, errorMessage = Some(msg))
        taskSpan.setStatus(StatusCode.ERROR)
        ExecutionOutcome(TaskExecResult.Failure(ti, msg), None, taskDuration)
      case e: TaskCancelledException =>
        val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
        logger.info(e.getMessage)
        internals.recordTaskExecution(ti.task.name, taskDuration, cacheHit = false, errorMessage = Some(e.getMessage))
        taskSpan.setStatus(StatusCode.ERROR)
        ExecutionOutcome(TaskExecResult.Cancelled(ti, e.getMessage), None, taskDuration)
      case NonFatal(e) =>
        val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
        val errMsg = ErrorMessages.describe(e)
        internals.recordTaskExecution(ti.task.name, taskDuration, cacheHit = false, errorMessage = Some(errMsg))
        logger.error(s"Error during execution of task ${ti.id}", e)
        notifyTaskFinished(ti, Some(e))
        taskSpan.recordException(e)
        taskSpan.setStatus(StatusCode.ERROR)
        ExecutionOutcome(TaskExecResult.Failure(ti, errMsg), None, taskDuration)
    } finally {
      DederGlobals.runningTaskThreads.get(requestId) match
        case null => ()
        case q    => q.remove(Thread.currentThread())
      taskSpan.end()
    }
  }

  private def getTransitiveResults(
      taskInstance: TaskInstance,
      taskResults: Map[String, TaskResult[?]],
      allTaskDeps: Seq[DefaultEdge]
  ) = {
    var transitiveResultsMap = Map.empty[Int, Seq[(String, TaskResult[?])]]
    var maxDepth = 0
    val visited = scala.collection.mutable.Set.empty[String]
    def go(ti: TaskInstance, depth: Int): Unit = {
      if visited.contains(ti.id) then return
      visited += ti.id
      if depth > maxDepth then maxDepth = depth
      val taskRes = taskResults(ti.id)
      transitiveResultsMap = transitiveResultsMap.updatedWith(depth) {
        case Some(values) =>
          Some(
            if values.exists(_._1 == ti.id) then values else values.appended(ti.id -> taskRes)
          )
        case None => Some(Seq(ti.id -> taskRes))
      }
      val depEdges = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq
      depEdges.foreach { depEdge =>
        val d = tasksGraph.getEdgeTarget(depEdge)
        if d.module != ti.module then go(d, depth + 1)
      }
    }
    allTaskDeps.foreach { depEdge =>
      val d = tasksGraph.getEdgeTarget(depEdge)
      if d.module != taskInstance.module then go(d, 0)
    }
    val transitiveResults = for i <- 0 to maxDepth yield transitiveResultsMap.getOrElse(i, Seq.empty)
    transitiveResults.map(_.sortBy(_._1).map(_._2))
  }

  /** The current module's transitive dependency modules, grouped into topological levels using
    * **longest-path ("max depth")** layering: a module sits one level below the deepest dependent
    * that reaches it. Consequently, flattening the levels yields an order in which every module
    * comes strictly after all modules that depend on it — i.e. shared foundational dependencies
    * come LAST, which is the correct classpath-shadowing order. Each module appears once; sorted
    * by id within a level for determinism. Derived from `modulesGraph` (the DederModule DAG),
    * independent of the task graph — so it is available to every task regardless of `transitive`. */
  private def dependentModulesTreeFor(module: DederModule): Seq[Seq[DederModule]] = {
    val depthOf = scala.collection.mutable.Map.empty[String, Int]
    val byId = scala.collection.mutable.Map.empty[String, DederModule]
    def go(m: DederModule, depth: Int): Unit = {
      val deeper = depthOf.get(m.id).forall(depth > _)
      if deeper then {
        depthOf(m.id) = depth
        byId(m.id) = m
        // re-descend whenever we found a longer path, so descendants are pushed deeper too
        // (DAG is acyclic — checked in TasksResolver — so this terminates)
        modulesGraph.outgoingEdgesOf(m).asScala.foreach(e => go(modulesGraph.getEdgeTarget(e), depth + 1))
      }
    }
    modulesGraph.outgoingEdgesOf(module).asScala.foreach(e => go(modulesGraph.getEdgeTarget(e), 0))
    if depthOf.isEmpty then Seq.empty
    else {
      val grouped = depthOf.toSeq.groupBy(_._2)
      (0 to depthOf.values.max)
        .map(d => grouped.getOrElse(d, Seq.empty).map(_._1).sorted.flatMap(byId.get))
        .filter(_.nonEmpty)
    }
  }

  private def notifyTaskFinished(ti: TaskInstance, error: Option[Throwable]): Unit =
    try onTaskFinished(ti, error)
    catch case NonFatal(e) => logger.warn(s"Failed to record the outcome of ${ti.id}", e)
}

object TasksExecutor {

  /** @param results one per target task instance
    * @param durations how long each target task instance took (not its dependencies), by task instance id
    */
  case class Results(results: Seq[TaskExecResult], durations: Map[String, Duration])
}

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
