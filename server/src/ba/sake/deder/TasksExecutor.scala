package ba.sake.deder

import java.util.concurrent.{Callable, ConcurrentHashMap, ExecutionException, ExecutorService, TimeUnit}
import java.util.concurrent.{ConcurrentLinkedQueue, LinkedBlockingQueue}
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
import io.opentelemetry.context.Context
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

  /** Runs the tasks concurrently, starting each one as soon as the tasks it depends on are done.
    *
    * @param taskInstances
    *   the tasks to run, in execution order (dependencies first). It is only used to order the results and the progress.
    */
  def execute(
      requestId: String,
      taskInstances: Seq[TaskInstance],
      moduleIds: Seq[String],
      taskName: String,
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger
  ): TasksExecutor.Results = {
    val plannedIds = taskInstances.map(_.id).toSet
    // sorted, for a stable choice of the reported failure when several dependencies failed
    val dependencyIds: Map[String, Seq[String]] = taskInstances.map { ti =>
      val ids = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq.map(edge => tasksGraph.getEdgeTarget(edge).id)
      ti.id -> ids.filter(plannedIds).sorted
    }.toMap
    val dependents: Map[String, Seq[TaskInstance]] =
      taskInstances.flatMap(ti => dependencyIds(ti.id).map(_ -> ti)).groupMap(_._1)(_._2)

    // All of this state is only touched by this thread; tasks run in forks, which send their outcome to `finished`.
    val unfinishedDependencies = scala.collection.mutable.Map.from(dependencyIds.view.mapValues(_.size))
    val ready = scala.collection.mutable.Queue.from(taskInstances.filter(ti => dependencyIds(ti.id).isEmpty))
    var taskResults = Map.empty[String, TaskResult[?]]
    val targetResults = Seq.newBuilder[TaskExecResult]
    val targetDurations = scala.collection.mutable.Map.empty[String, Duration]
    // root failure of each task instance that failed, or was skipped because of a failed dependency
    val rootFailures = scala.collection.mutable.Map.empty[String, TaskExecResult.Failure]
    var running = Set.empty[String]
    var completed = Vector.empty[String]
    var failed = Vector.empty[String]
    var skipped = Vector.empty[String]

    def addTargetResult(result: TaskExecResult): Unit =
      if isTargetTask(result.taskInstance, taskName, moduleIds) then targetResults += result

    // Only the task's own dependencies matter: e.g. failed tests don't skip tasks that just need the compiled classes.
    // Skipped dependencies pass on their root failure.
    def failedDependency(ti: TaskInstance): Option[TaskExecResult.Failure] =
      dependencyIds(ti.id).flatMap(rootFailures.get).headOption

    def releaseDependents(ti: TaskInstance): Unit =
      dependents.getOrElse(ti.id, Seq.empty).foreach { dependent =>
        val left = unfinishedDependencies(dependent.id) - 1
        unfinishedDependencies(dependent.id) = left
        if left == 0 then ready += dependent
      }

    def recordOutcome(outcome: ExecutionOutcome): Unit = {
      val ti = outcome.result.taskInstance
      running -= ti.id
      if isTargetTask(ti, taskName, moduleIds) then targetDurations(ti.id) = outcome.duration
      addTargetResult(outcome.result)
      outcome.result match {
        case s: TaskExecResult.Success =>
          completed = completed.appended(ti.id)
          outcome.taskResult.foreach(tr => taskResults = taskResults.updated(ti.id, tr))
          if !ti.task.isResultSuccessfulUnsafe(s.value) then
            // Task produced an unsuccessful result (e.g. compile with errors).
            // Mark it as failed so tasks that depend on it get skipped, but keep
            // the Success in targetResults so the task's own summary still works.
            rootFailures(ti.id) = TaskExecResult.Failure(
              ti,
              TaskExecResult.unsuccessfulResultError(s.value),
              reportedByTask = true,
              unsuccessfulValue = Some(s.value)
            )
        case f: TaskExecResult.Failure =>
          failed = failed.appended(ti.id)
          rootFailures(ti.id) = f
        case c: TaskExecResult.Cancelled =>
          failed = failed.appended(ti.id)
          rootFailures(ti.id) = TaskExecResult.Failure(ti, c.message, cancelled = true)
        case _: TaskExecResult.Skipped => // tasks that ran are never skipped
      }
      releaseDependents(ti)
    }

    def reportProgress(): Unit = {
      // immutable snapshots, because the progress is computed later, when somebody asks for it
      val (runningNow, completedNow, failedNow, skippedNow) = (running, completed, failed, skipped)
      internals.updateTaskProgress(
        requestId, {
          val finishedOrRunning = runningNow ++ completedNow ++ failedNow ++ skippedNow
          TaskStageProgress(
            currentStage = completedNow.size + failedNow.size + skippedNow.size,
            totalStages = taskInstances.size,
            completed = completedNow,
            failed = failedNow,
            skipped = skippedNow,
            running = taskInstances.map(_.id).filter(runningNow),
            pending = taskInstances.map(_.id).filterNot(finishedOrRunning)
          )
        }
      )
    }

    // task spans are children of the request's span; the context is not inherited by forks
    val parentContext = Context.current()
    supervised {
      val finished = LinkedBlockingQueue[ExecutionOutcome]()
      while ready.nonEmpty || running.nonEmpty do {
        while ready.nonEmpty do {
          val ti = ready.dequeue()
          failedDependency(ti) match {
            case Some(cause) =>
              rootFailures(ti.id) = cause
              skipped = skipped.appended(ti.id)
              addTargetResult(TaskExecResult.Skipped(ti, cause))
              releaseDependents(ti)
            case None =>
              running += ti.id
              val resultsSoFar = taskResults
              // an unexpected (fatal) error ends the whole scope and is rethrown from it
              forkUser {
                // `add`, not `put`: put throws if a cancellation interrupted this thread while the task was finishing
                finished.add(
                  executeSingleTask(ti, projectConfig, resultsSoFar, args, watch, serverNotificationsLogger, dependencyResolver, requestId, parentContext)
                )
              }
          }
        }
        reportProgress()
        if running.nonEmpty then {
          recordOutcome(finished.take())
          // handle everything that finished in the meantime
          Iterator.continually(finished.poll()).takeWhile(_ != null).foreach(recordOutcome)
        }
      }
    }

    // tasks finish in any order, but callers (summaries, errors) should see a stable one
    val planOrder = taskInstances.map(_.id).zipWithIndex.toMap
    TasksExecutor.Results(targetResults.result().sortBy(r => planOrder(r.taskInstance.id)), targetDurations.toMap)
  }

  private def executeSingleTask(
      ti: TaskInstance,
      projectConfig: DederProject,
      taskResults: Map[String, TaskResult[?]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolver,
      requestId: String,
      parentContext: Context
  ): ExecutionOutcome = {
    // don't start anything new once the request is cancelled, also tasks that don't depend on a cancelled one
    if isCancelled(requestId) then
      return ExecutionOutcome(TaskExecResult.Cancelled(ti, cancelledMessage(ti)), None, Duration.ZERO)

    val taskStartNanos = System.nanoTime()
    val taskSpan = OTEL.TRACER.spanBuilder(ti.id).setParent(parentContext).startSpan()

    try {
      DederGlobals.runningTaskThreads
        .computeIfAbsent(requestId, _ => new ConcurrentLinkedQueue[Thread]())
        .add(Thread.currentThread())

      Using.resource(taskSpan.makeCurrent()) { scope =>
        val allTaskDeps = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq
        val sameModuleResults = allTaskDeps.flatMap { depEdge =>
          val d = tasksGraph.getEdgeTarget(depEdge)
          val depRes = taskResults(d.id)
          Option.when(d.module == ti.module)(depRes)
        }
        val otherModulesResults =
          ti.task.otherModulesDeps(ti.module).map((module, task) => taskResults(s"${module.id}.${task.name}"))
        val depResults = sameModuleResults ++ otherModulesResults
        val transitiveResults = getTransitiveResults(ti, taskResults, allTaskDeps)
        val dependentModulesTree = dependentModulesTreeFor(ti.module)
        val (taskRes, changed, fromCache) = ti.task.executeUnsafe(
          projectConfig, ti.module, depResults, transitiveResults, dependentModulesTree,
          args, watch, serverNotificationsLogger, dependencyResolver
        )
        // If the request was cancelled, clean up and throw so the task is
        // recorded as Cancelled rather than Success or Failure.
        if isCancelled(requestId) then {
          ti.task.cleanupAfterCancellation(ti.module)
          throw TaskCancelledException(cancelledMessage(ti))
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
        if isCancelled(requestId) then {
          ti.task.cleanupAfterCancellation(ti.module)
          val taskDuration = Duration.ofNanos(System.nanoTime() - taskStartNanos)
          val msg = cancelledMessage(ti)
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

  private def isCancelled(requestId: String): Boolean =
    Option(DederGlobals.cancellationTokens.get(requestId)).exists(_.get())

  private def cancelledMessage(ti: TaskInstance): String =
    s"Task '${ti.task.name}' on module '${ti.moduleId}' was cancelled"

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
