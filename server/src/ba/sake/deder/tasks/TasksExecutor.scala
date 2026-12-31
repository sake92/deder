package ba.sake.deder.tasks

import java.util.concurrent.{ConcurrentLinkedQueue, LinkedBlockingQueue}
import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.Using
import org.jgrapht.graph.{DefaultEdge, SimpleDirectedGraph}
import com.typesafe.scalalogging.StrictLogging
import ox.{supervised, forkUser}
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.DederModule
import ba.sake.deder.deps.DependencyResolver
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context

class TasksExecutor(
    projectConfig: DederProject,
    modulesGraph: SimpleDirectedGraph[DederModule, DefaultEdge],
    tasksGraph: SimpleDirectedGraph[TaskInstance, DefaultEdge],
    dependencyResolver: DependencyResolver,
    internals: DederProjectInternalsImpl,
    // called after each task that ran, with its error if it failed (not when cancelled or skipped)
    onTaskFinished: (TaskInstance, Option[Throwable]) => Unit = (_, _) => ()
) extends StrictLogging {

  private sealed trait TaskEvent
  /** The same task of dependent modules can start with this result, but the task still runs. */
  private case class EarlyResult(ti: TaskInstance, result: TaskResult[?]) extends TaskEvent
  private case class ExecutionOutcome(result: TaskExecResult, taskResult: Option[TaskResult[?]], duration: Duration)
      extends TaskEvent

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
    // Pipelining: results of running tasks, tasks that started with them, and those of them that finished first
    var earlyResults = Map.empty[String, TaskResult[?]]
    val startedEarly = scala.collection.mutable.Set.empty[String]
    var waitingForDependencies = Vector.empty[ExecutionOutcome]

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
        if left == 0 && !startedEarly(dependent.id) then ready += dependent
      }

    /** Starts tasks of dependent modules whose other dependencies are all done. */
    def startDependentsEarly(ti: TaskInstance): Unit =
      if earlyResults.nonEmpty then dependents.getOrElse(ti.id, Seq.empty).foreach { dependent =>
        val notDone = tasksGraph.outgoingEdgesOf(dependent).asScala.toSeq
          .map(tasksGraph.getEdgeTarget)
          .filterNot(d => taskResults.contains(d.id))
        def onlyEarly = notDone.forall { d =>
          d.module != dependent.module && d.task.name == dependent.task.name && earlyResults.contains(d.id)
        }
        if notDone.nonEmpty && !startedEarly(dependent.id) && onlyEarly &&
          failedDependency(dependent).isEmpty &&
          dependent.task.canStartEarlyUnsafe(directDepResults(dependent, taskResults), notDone.map(d => earlyResults(d.id)))
        then {
          startedEarly += dependent.id
          ready += dependent
        }
      }

    def handleEvent(event: TaskEvent): Unit = event match {
      case EarlyResult(ti, result) =>
        earlyResults = earlyResults.updated(ti.id, result)
        startDependentsEarly(ti)
      case outcome: ExecutionOutcome =>
        // A task that started early isn't done before its dependencies: tasks after it need their class files too.
        waitingForDependencies = waitingForDependencies.appended(outcome)
        var next = waitingForDependencies.find(isRecordable)
        while next.isDefined do {
          waitingForDependencies = waitingForDependencies.filterNot(_ eq next.get)
          recordOutcome(next.get)
          next = waitingForDependencies.find(isRecordable)
        }
    }

    def isRecordable(outcome: ExecutionOutcome): Boolean =
      unfinishedDependencies(outcome.result.taskInstance.id) == 0

    def recordOutcome(outcome: ExecutionOutcome): Unit = {
      val ti = outcome.result.taskInstance
      running -= ti.id
      earlyResults -= ti.id
      if startedEarly(ti.id) then
        failedDependency(ti) match {
          case Some(cause) =>
            rootFailures(ti.id) = cause
            skipped = skipped.appended(ti.id)
            addTargetResult(TaskExecResult.Skipped(ti, cause))
            releaseDependents(ti)
            return
          case None =>
        }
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
      // the rest of their dependencies may have had early results already
      startDependentsEarly(ti)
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
      val finished = LinkedBlockingQueue[TaskEvent]()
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
              val resultsSoFar = earlyResults ++ taskResults
              // an unexpected (fatal) error ends the whole scope and is rethrown from it
              forkUser {
                // `add`, not `put`: put throws if a cancellation interrupted this thread while the task was finishing
                finished.add(
                  executeSingleTask(ti, projectConfig, resultsSoFar, args, watch, serverNotificationsLogger, dependencyResolver, requestId, parentContext, early => finished.add(EarlyResult(ti, early)))
                )
              }
          }
        }
        reportProgress()
        if running.nonEmpty then {
          handleEvent(finished.take())
          // handle everything that finished in the meantime
          Iterator.continually(finished.poll()).takeWhile(_ != null).foreach(handleEvent)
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
      parentContext: Context,
      onEarlyResult: TaskResult[?] => Unit
  ): ExecutionOutcome = {
    // don't start anything new once the request is cancelled, also tasks that don't depend on a cancelled one
    if isCancelled(requestId) then
      return ExecutionOutcome(TaskExecResult.Cancelled(ti, cancelledMessage(ti)), None, Duration.ZERO)

    val taskStartNanos = System.nanoTime()
    val taskSpan = OTEL.TRACER.spanBuilder(ti.id).setParent(parentContext).startSpan()
    if taskSpan.isRecording then
      val dependencyIds = tasksGraph.outgoingEdgesOf(ti).asScala.map(tasksGraph.getEdgeTarget(_).id).toSeq.sorted
      taskSpan.setAttribute(TasksExecutor.DependsOnAttribute, dependencyIds.asJava)

    try {
      DederGlobals.runningTaskThreads
        .computeIfAbsent(requestId, _ => new ConcurrentLinkedQueue[Thread]())
        .add(Thread.currentThread())

      Using.resource(taskSpan.makeCurrent()) { scope =>
        val allTaskDeps = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq
        val depResults = directDepResults(ti, taskResults)
        val transitiveResults = getTransitiveResults(ti, taskResults, allTaskDeps)
        val dependentModulesTree = dependentModulesTreeFor(ti.module)
        val (taskRes, changed, fromCache) = ti.task.executeUnsafe(
          projectConfig, ti.module, depResults, transitiveResults, dependentModulesTree,
          args, watch, serverNotificationsLogger, dependencyResolver, onEarlyResult
        )
        // If the request was cancelled, clean up and throw so the task is
        // recorded as Cancelled rather than Success or Failure.
        if isCancelled(requestId) then {
          ti.task.cleanupAfterCancellation(ti.module)
          throw TaskCancelledException(cancelledMessage(ti))
        }
        taskSpan.setAttribute(TasksExecutor.FromCacheAttribute, fromCache)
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

  /** Results of the dependencies in the same module, and of explicit ones in other modules. */
  private def directDepResults(ti: TaskInstance, taskResults: Map[String, TaskResult[?]]): Seq[TaskResult[?]] = {
    val sameModuleResults = tasksGraph.outgoingEdgesOf(ti).asScala.toSeq
      .map(tasksGraph.getEdgeTarget)
      .filter(_.module == ti.module)
      .map(d => taskResults(d.id))
    val otherModulesResults =
      ti.task.otherModulesDeps(ti.module).map((module, task) => taskResults(s"${module.id}.${task.name}"))
    sameModuleResults ++ otherModulesResults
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

  // attributes of the task spans, used by docs/content/howtos/profile-builds.md
  private val DependsOnAttribute = AttributeKey.stringArrayKey("task.dependsOn")
  private val FromCacheAttribute = AttributeKey.booleanKey("task.fromCache")

  /** @param results one per target task instance
    * @param durations how long each target task instance took (not its dependencies), by task instance id
    */
  case class Results(results: Seq[TaskExecResult], durations: Map[String, Duration])
}
