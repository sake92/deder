package ba.sake.deder.tooling

import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.{*, given}
import ba.sake.deder.*
import ba.sake.deder.tooling.JsonRpc.{Codes, Error}

/** Implements the methods of the Deder Tooling Protocol. Each returns the JSON of its result, or an error. */
class ToolingHandlers(projectState: DederProjectState, internals: DederProjectInternalsImpl) extends StrictLogging {

  private case class PendingRun(task: String, moduleIds: Seq[String], startTime: Instant)

  // tasks/run requests started but not yet registered by the server, so requests/get finds them right away
  private val pendingRuns = new ConcurrentHashMap[String, PendingRun]()

  def handle(method: String, params: Json): Either[Error, String] =
    try {
      method match {
        case "server/info"      => Right(serverInfo.toJson())
        case "modules/list"     => withState(state => Right(modules(state).toJson()))
        case "tasks/list"       => JsonRpc.decodeParams[TasksListParams](params).flatMap(tasks).map(_.toJson())
        case "tasks/plan"       => JsonRpc.decodeParams[TasksPlanParams](params).flatMap(plan).map(_.toJson())
        case "tasks/run"        => JsonRpc.decodeParams[TasksRunParams](params).flatMap(run).map(_.toJson())
        case "requests/list"    => Right(requestsList.toJson())
        case "requests/get"     => JsonRpc.decodeParams[RequestIdParams](params).flatMap(requestGet).map(_.toJson())
        case "requests/history" =>
          JsonRpc.decodeParams[RequestsHistoryParams](params).map(p => history(p.limit).toJson())
        case "requests/output" => JsonRpc.decodeParams[RequestsOutputParams](params).flatMap(output).map(_.toJson())
        case "requests/cancel" =>
          JsonRpc
            .decodeParams[RequestIdParams](params)
            .map(p => CancelResultDto(internals.cancelRequest(p.requestId)).toJson())
        case "stats/tasks"  => Right(taskStats.toJson())
        case "caches/list"  => Right(caches.toJson())
        case "caches/purge" =>
          val res = internals.purgeInMemoryCaches()
          Right(PurgeResultDto(res.cachesCleared, res.historyEntriesRemoved).toJson())
        case "plugins/list" => Right(plugins.toJson())
        case other          => Left(Error(Codes.MethodNotFound, s"Method not found: $other"))
      }
    } catch {
      case NonFatal(e) =>
        logger.warn(s"Tooling method '$method' failed", e)
        Left(Error(Codes.InternalError, s"Internal error: ${Option(e.getMessage).getOrElse(e.toString)}"))
    }

  private def withState[T](f: DederProjectStateData => Either[Error, T]): Either[Error, T] =
    projectState.readState(useLastGood = false) match {
      case Left(err)    => Left(JsonRpc.projectNotLoaded(err))
      case Right(state) => f(state)
    }

  private def serverInfo: ServerInfoDto = {
    val runtime = Runtime.getRuntime
    val configError = projectState.readState(useLastGood = false).left.toOption
    ServerInfoDto(
      serverVersion = Option(DederGlobals.version).getOrElse("unknown"),
      protocolVersion = ToolingHandlers.ProtocolVersion,
      projectRoot = DederGlobals.projectRootDir.toString,
      pid = ProcessHandle.current().pid(),
      startTime = internals.serverStartTime.toString,
      uptimeMillis = internals.serverUptime.toMillis,
      requestsServed = internals.totalRequestsServed,
      requestErrors = internals.totalErrors,
      projectLoaded = configError.isEmpty,
      configError = configError,
      jvm = JvmInfoDto(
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

  private def modules(state: DederProjectStateData): Seq[ModuleDto] =
    state.projectConfig.modules.asScala.toSeq.map { m =>
      import ba.sake.deder.config.DederProject.{ScalaJsModule, ScalaModule, ScalaNativeModule}
      ModuleDto(
        id = m.id,
        `type` = m.`type`.toString,
        root = m.root,
        moduleDeps = m.moduleDeps.asScala.toSeq.map(_.id),
        scalaVersion = m match { case s: ScalaModule => Option(s.scalaVersion); case _ => None },
        scalaJsVersion = m match { case s: ScalaJsModule => Option(s.scalaJsVersion); case _ => None },
        scalaNativeVersion = m match { case s: ScalaNativeModule => Option(s.scalaNativeVersion); case _ => None }
      )
    }

  private def tasks(params: TasksListParams): Either[Error, Seq[TaskDto]] = withState { state =>
    val pluginByTask =
      internals.loadedPlugins.flatMap(p => p.taskNames.map(_ -> p.id)).toMap
    def toDto(task: Task[?, ?, ?]) =
      TaskDto(
        name = task.name,
        description = task.description,
        category = task.category,
        kind = ToolingHandlers.kindName(task.kind),
        supportedModuleTypes = task.supportedModuleTypes.toSeq.map(_.toString).sorted,
        singleton = task.singleton,
        plugin = pluginByTask.get(task.name)
      )
    params.moduleId match {
      case Some(moduleId) =>
        state.tasksResolver.publicTaskInstancesPerModule.get(moduleId) match {
          case Some(instances) => Right(instances.map(ti => toDto(ti.task)).sortBy(_.name))
          case None            => Left(JsonRpc.notFound("module", s"Module not found: $moduleId"))
        }
      case None =>
        Right(state.tasksRegistry.all.filterNot(_.internal).map(toDto).distinctBy(_.name).sortBy(_.name))
    }
  }

  private def plan(params: TasksPlanParams): Either[Error, PlanDto] = withState { state =>
    internals.resolveInvocation(params.task, params.moduleIds.getOrElse(Seq.empty)) match {
      case Left(msg) => Left(Error(Codes.InvalidParams, msg))
      case Right(moduleIds) =>
        val stages = state.executionPlanner.getExecStages(moduleIds, params.task)
        Right(PlanDto(stages.map(_.map(_.id).sorted)))
    }
  }

  private def run(params: TasksRunParams): Either[Error, RunResultDto] =
    withState(_ => Right(())).flatMap { _ =>
      internals.resolveInvocation(params.task, params.moduleIds.getOrElse(Seq.empty)) match {
        case Left(msg) => Left(Error(Codes.InvalidParams, msg))
        case Right(moduleIds) =>
          val requestId = UUID.randomUUID().toString
          pendingRuns.put(requestId, PendingRun(params.task, moduleIds, Instant.now()))
          Thread
            .ofVirtual()
            .name(s"tooling-run-$requestId")
            .start(ProjectContext.runnable {
              try {
                val result = internals.runInvocation(
                  requestId,
                  CallerType.Tooling,
                  params.task,
                  moduleIds,
                  params.args.getOrElse(Seq.empty),
                  _ => () // the output is kept by RequestOutputs, read with requests/output
                )
                result.error.foreach(err => logger.warn(s"Tooling run $requestId failed: $err"))
              } finally {
                pendingRuns.remove(requestId)
                internals.outputs.finish(requestId)
              }
            })
          Right(RunResultDto(requestId))
      }
    }

  private def requestsList: Seq[RequestDto] = {
    val live = internals.allRequestStatuses.filter(_.state != RequestState.COMPLETED).map(liveDto)
    val liveIds = live.map(_.requestId).toSet
    val pending = pendingRuns.asScala.toSeq.collect {
      case (id, p) if !liveIds.contains(id) && !isCompleted(id) => pendingDto(id, p)
    }
    (live ++ pending).sortBy(_.startTime)
  }

  private def requestGet(params: RequestIdParams): Either[Error, RequestDto] =
    findRequest(params.requestId).toRight(JsonRpc.notFound("request", s"Request not found: ${params.requestId}"))

  private def findRequest(requestId: String): Option[RequestDto] =
    internals
      .requestStatus(requestId)
      .filter(_.state != RequestState.COMPLETED)
      .map(liveDto)
      .orElse(internals.recentHistory.find(_.requestId == requestId).map(completedDto))
      .orElse(Option(pendingRuns.get(requestId)).map(pendingDto(requestId, _)))

  private def isCompleted(requestId: String): Boolean =
    internals.recentHistory.exists(_.requestId == requestId)

  private def history(limit: Option[Int]): Seq[RequestDto] =
    internals.recentHistory.take(limit.getOrElse(Int.MaxValue).max(0)).map(completedDto)

  private def output(params: RequestsOutputParams): Either[Error, OutputPageDto] = {
    val from = params.from.getOrElse(0L).max(0L)
    internals.outputs.read(params.requestId, from) match {
      case Some(page) => Right(OutputPageDto(page.entries, page.next, page.finished, page.truncated))
      case None =>
        findRequest(params.requestId) match {
          // known request without kept output: not started yet, or its output was evicted
          case Some(req) =>
            val done = req.finished.isDefined
            Right(OutputPageDto(Seq.empty, from, finished = done, truncated = done && from == 0))
          case None => Left(JsonRpc.notFound("request", s"Request not found: ${params.requestId}"))
        }
    }
  }

  private def taskStats: Seq[TaskStatsDto] =
    internals.allTaskStats.map { (name, stats) =>
      val d = stats.duration
      TaskStatsDto(
        task = name,
        executions = stats.executions,
        cacheHits = stats.cacheHits,
        errors = stats.errors,
        lastError = stats.lastError,
        durationMillis = DurationStatsDto(
          d.min.toMillis,
          d.max.toMillis,
          d.mean.toMillis,
          d.p50.toMillis,
          d.p95.toMillis,
          d.p99.toMillis
        )
      )
    }

  private def caches: Seq[CacheDto] =
    internals.inMemoryCachesStats.toSeq.sortBy(_._1).map { (name, s) =>
      CacheDto(name, s.estimatedSize, s.hitCount, s.missCount, s.hitRate, s.evictionCount)
    }

  private def plugins: Seq[PluginDto] =
    internals.loadedPlugins.map(p => PluginDto(p.id, p.error.isEmpty, p.error, p.taskNames))

  private def liveDto(rs: RequestStatus): RequestDto =
    RequestDto(
      requestId = rs.requestId,
      caller = ToolingHandlers.callerName(rs.caller),
      task = rs.taskName,
      moduleIds = rs.moduleIds,
      startTime = rs.startTime.toString,
      state = rs.state.toString,
      lockProgress = rs.lockProgress.map(lp => LockProgressDto(lp.acquired, lp.total, lp.blockingOn, lp.heldBy)),
      stageProgress = rs.taskProgress.map(tp =>
        StageProgressDto(tp.currentStage, tp.totalStages, tp.completed, tp.failed, tp.skipped, tp.running, tp.pending)
      ),
      finished = None
    )

  private def completedDto(cr: CompletedRequest): RequestDto =
    RequestDto(
      requestId = cr.requestId,
      caller = ToolingHandlers.callerName(cr.caller),
      task = cr.taskName,
      moduleIds = cr.moduleIds,
      startTime = cr.startTime.toString,
      state = RequestState.COMPLETED.toString,
      lockProgress = None,
      stageProgress = None,
      finished = Some(
        FinishedDto(
          durationMillis = cr.duration.toMillis,
          success = cr.success,
          error = cr.error,
          outcomes = Option.when(cr.outcomes.nonEmpty)(
            cr.outcomes.map(o => OutcomeDto(o.moduleId, o.success, o.error, o.fromCache))
          ),
          summary = internals.summary(cr.requestId)
        )
      )
    )

  private def pendingDto(requestId: String, p: PendingRun): RequestDto =
    RequestDto(
      requestId = requestId,
      caller = ToolingHandlers.callerName(CallerType.Tooling),
      task = p.task,
      moduleIds = p.moduleIds,
      startTime = p.startTime.toString,
      state = RequestState.QUEUED.toString,
      lockProgress = None,
      stageProgress = None,
      finished = None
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
}
