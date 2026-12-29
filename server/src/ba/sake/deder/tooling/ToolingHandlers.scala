package ba.sake.deder.tooling

import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.project.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.ekser.{RpcError, RpcException}
import ba.sake.deder.tooling.generated.models as dtp

/** Implements the methods of the Deder Tooling Protocol, for the generated routes
  * ([[ba.sake.deder.tooling.generated.servers.ToolingServer]]). Each returns its result, or throws [[RpcException]].
  * The results are the protocol's models, mapped from server internals: changing internals must not change them.
  */
class ToolingHandlers(projectState: DederProjectState, internals: DederProjectInternalsImpl) extends StrictLogging {

  private val taskInvoker = TaskInvoker(projectState)

  private case class PendingRun(task: String, moduleIds: Seq[String], startTime: Instant)

  // tasks/run requests started but not yet registered by the server, so requests/get finds them right away
  private val pendingRuns = new ConcurrentHashMap[String, PendingRun]()

  def serverInfo(): dtp.ServerInfo = {
    val runtime = Runtime.getRuntime
    val configError = projectState.readState(useLastGood = false).left.toOption
    dtp.ServerInfo(
      serverVersion = Option(DederGlobals.version).getOrElse("unknown"),
      protocolVersion = ToolingHandlers.ProtocolVersion,
      projectRoot = DederGlobals.projectRootDir.toString,
      pid = ProcessHandle.current().pid(),
      startTime = internals.serverStartTime,
      uptimeMillis = internals.serverUptime.toMillis,
      requestsServed = internals.totalRequestsServed,
      requestErrors = internals.totalErrors,
      projectLoaded = configError.isEmpty,
      configError = configError,
      jvm = dtp.JvmInfo(
        javaVersion = System.getProperty("java.version"),
        javaVendor = System.getProperty("java.vendor"),
        osName = System.getProperty("os.name"),
        osArch = System.getProperty("os.arch"),
        processors = runtime.availableProcessors(),
        heapUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
        heapMaxBytes = runtime.maxMemory()
      )
    )
  }

  def modules(): Seq[dtp.Module] = withState { state =>
    state.projectConfig.modules.asScala.toSeq.map { m =>
      import ba.sake.deder.config.DederProject.{ScalaJsModule, ScalaModule, ScalaNativeModule}
      dtp.Module(
        id = m.id,
        `type` = m.`type`.toString,
        root = m.root,
        moduleDeps = m.moduleDeps.asScala.toSeq.map(_.id),
        scalaVersion = m match { case s: ScalaModule => Option(s.scalaVersion); case _ => None },
        scalaJsVersion = m match { case s: ScalaJsModule => Option(s.scalaJsVersion); case _ => None },
        scalaNativeVersion = m match { case s: ScalaNativeModule => Option(s.scalaNativeVersion); case _ => None }
      )
    }
  }

  def tasks(moduleId: Option[String]): Seq[dtp.Task] = withState { state =>
    val pluginByTask =
      internals.loadedPlugins.flatMap(p => p.taskNames.map(_ -> p.id)).toMap
    def toModel(task: Task[?, ?, ?]) =
      dtp.Task(
        name = task.name,
        description = task.description,
        category = task.category,
        kind = ToolingHandlers.kindName(task.kind),
        supportedModuleTypes = task.supportedModuleTypes.toSeq.map(_.toString).sorted,
        singleton = task.singleton,
        plugin = pluginByTask.get(task.name)
      )
    moduleId match {
      case Some(moduleId) =>
        state.tasksResolver.publicTaskInstancesPerModule.get(moduleId) match {
          case Some(instances) => instances.map(ti => toModel(ti.task)).sortBy(_.name)
          case None            => throw RpcException(JsonRpc.notFound("module", s"Module not found: $moduleId"))
        }
      case None =>
        state.tasksRegistry.all.filterNot(_.internal).map(toModel).distinctBy(_.name).sortBy(_.name)
    }
  }

  def plan(task: String, moduleSelectors: Seq[String]): dtp.Plan = withState { state =>
    val moduleIds = resolveInvocation(task, moduleSelectors)
    val stages = state.executionPlanner.getExecStages(moduleIds, task)
    dtp.Plan(stages.map(_.map(_.id).sorted))
  }

  def run(task: String, moduleSelectors: Seq[String], args: Seq[String]): dtp.RunResult = withState { _ =>
    val moduleIds = resolveInvocation(task, moduleSelectors)
    val requestId = UUID.randomUUID().toString
    pendingRuns.put(requestId, PendingRun(task, moduleIds, Instant.now()))
    Thread
      .ofVirtual()
      .name(s"tooling-run-$requestId")
      .start(ProjectContext.runnable {
        try {
          val result = taskInvoker.runInvocation(
            requestId,
            CallerType.Tooling,
            task,
            moduleIds,
            args,
            _ => () // the output is kept by RequestOutputs, read with requests/output
          )
          result.error.foreach(err => logger.warn(s"Tooling run $requestId failed: $err"))
        } finally {
          pendingRuns.remove(requestId)
          internals.outputs.finish(requestId)
        }
      })
    dtp.RunResult(requestId)
  }

  def requests(): Seq[dtp.Request] = {
    val live = internals.allRequestStatuses.filter(_.state != RequestState.COMPLETED).map(liveModel)
    val liveIds = live.map(_.requestId).toSet
    val pending = pendingRuns.asScala.toSeq.collect {
      case (id, p) if !liveIds.contains(id) && !isCompleted(id) => pendingModel(id, p)
    }
    (live ++ pending).sortBy(_.startTime)
  }

  def request(requestId: String): dtp.Request =
    findRequest(requestId).getOrElse(throw requestNotFound(requestId))

  def history(limit: Option[Int]): Seq[dtp.Request] =
    internals.recentHistory.take(limit.getOrElse(Int.MaxValue).max(0)).map(completedModel)

  def output(requestId: String, fromParam: Option[Long]): dtp.OutputPage = {
    val from = fromParam.getOrElse(0L).max(0L)
    internals.outputs.read(requestId, from) match {
      case Some(page) => dtp.OutputPage(page.next, page.finished, page.truncated, page.entries)
      case None =>
        findRequest(requestId) match {
          // known request without kept output: not started yet, or its output was evicted
          case Some(req) =>
            val done = req.finished.isDefined
            dtp.OutputPage(from, finished = done, truncated = done && from == 0)
          case None => throw requestNotFound(requestId)
        }
    }
  }

  def cancel(requestId: String): dtp.CancelResult =
    dtp.CancelResult(internals.cancelRequest(requestId))

  def taskStats(): Seq[dtp.TaskStats] =
    internals.allTaskStats.map { (name, stats) =>
      val d = stats.duration
      dtp.TaskStats(
        task = name,
        executions = stats.executions,
        cacheHits = stats.cacheHits,
        errors = stats.errors,
        lastError = stats.lastError,
        durationMillis = dtp.DurationStats(
          d.min.toMillis,
          d.max.toMillis,
          d.mean.toMillis,
          d.p50.toMillis,
          d.p95.toMillis,
          d.p99.toMillis
        )
      )
    }

  def caches(): Seq[dtp.Cache] =
    internals.inMemoryCachesStats.toSeq.sortBy(_._1).map { (name, s) =>
      dtp.Cache(name, s.estimatedSize, s.hitCount, s.missCount, s.hitRate, s.evictionCount)
    }

  def purgeCaches(): dtp.PurgeResult = {
    val res = internals.purgeInMemoryCaches()
    dtp.PurgeResult(res.cachesCleared, res.historyEntriesRemoved)
  }

  def plugins(): Seq[dtp.Plugin] =
    internals.loadedPlugins.map(p => dtp.Plugin(p.id, p.error.isEmpty, p.error, p.taskNames))

  private def withState[T](f: DederProjectStateData => T): T =
    projectState.readState(useLastGood = false) match {
      case Left(err)    => throw RpcException(JsonRpc.projectNotLoaded(err))
      case Right(state) => f(state)
    }

  /** The module ids a task runs on; an unknown task or module is -32602. */
  private def resolveInvocation(task: String, moduleSelectors: Seq[String]): Seq[String] =
    taskInvoker.resolveInvocation(task, moduleSelectors) match {
      case Left(msg)        => throw RpcException(RpcError(RpcError.InvalidParamsCode, msg))
      case Right(moduleIds) => moduleIds
    }

  private def requestNotFound(requestId: String) =
    RpcException(JsonRpc.notFound("request", s"Request not found: $requestId"))

  private def findRequest(requestId: String): Option[dtp.Request] =
    internals
      .requestStatus(requestId)
      .filter(_.state != RequestState.COMPLETED)
      .map(liveModel)
      .orElse(internals.recentHistory.find(_.requestId == requestId).map(completedModel))
      .orElse(Option(pendingRuns.get(requestId)).map(pendingModel(requestId, _)))

  private def isCompleted(requestId: String): Boolean =
    internals.recentHistory.exists(_.requestId == requestId)

  private def liveModel(rs: RequestStatus): dtp.Request =
    dtp.Request(
      requestId = rs.requestId,
      caller = ToolingHandlers.callerName(rs.caller),
      task = rs.taskName,
      startTime = rs.startTime,
      state = ToolingHandlers.state(rs.state),
      moduleIds = rs.moduleIds,
      lockProgress = rs.lockProgress.map(lp => dtp.LockProgress(lp.acquired, lp.total, lp.blockingOn, lp.heldBy)),
      stageProgress = rs.taskProgress.map(tp =>
        dtp.StageProgress(tp.currentStage, tp.totalStages, tp.completed, tp.failed, tp.skipped, tp.running, tp.pending)
      )
    )

  private def completedModel(cr: CompletedRequest): dtp.Request =
    dtp.Request(
      requestId = cr.requestId,
      caller = ToolingHandlers.callerName(cr.caller),
      task = cr.taskName,
      startTime = cr.startTime,
      state = dtp.RequestState.COMPLETED,
      moduleIds = cr.moduleIds,
      finished = Some(
        dtp.Finished(
          durationMillis = cr.duration.toMillis,
          success = cr.success,
          cancelled = Some(cr.cancelled),
          error = cr.error,
          outcomes = cr.outcomes.map(o => dtp.Outcome(o.moduleId, o.success, o.fromCache, o.error, o.durationMillis)),
          summary = internals.summary(cr.requestId)
        )
      )
    )

  private def pendingModel(requestId: String, p: PendingRun): dtp.Request =
    dtp.Request(
      requestId = requestId,
      caller = ToolingHandlers.callerName(CallerType.Tooling),
      task = p.task,
      startTime = p.startTime,
      state = dtp.RequestState.QUEUED,
      moduleIds = p.moduleIds
    )
}

object ToolingHandlers {
  val ProtocolVersion = "1.0"

  def callerName(caller: CallerType): String = caller.toString.toLowerCase

  def kindName(kind: TaskKind): String = kind match {
    case TaskKind.Standard          => "standard"
    case TaskKind.SourceGenerator   => "sourceGenerator"
    case TaskKind.ResourceGenerator => "resourceGenerator"
  }

  def state(state: RequestState): dtp.RequestState = state match {
    case RequestState.QUEUED          => dtp.RequestState.QUEUED
    case RequestState.ACQUIRING_LOCKS => dtp.RequestState.ACQUIRING_LOCKS
    case RequestState.EXECUTING       => dtp.RequestState.EXECUTING
    case RequestState.COMPLETED       => dtp.RequestState.COMPLETED
  }
}
