package ba.sake.deder.tuidashboard.model

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import ba.sake.deder.tooling.client.DederToolingClient
import ba.sake.deder.tooling.protocol.models.*

/** Reads the Deder server over the Deder Tooling Protocol, see
  * https://sake92.github.io/deder/reference/tooling-protocol.html
  *
  * Turns protocol results into the dashboard's view models.
  */
final class DederApi(socketPath: Path) {
  import DederApi.*

  private val client = DederToolingClient(socketPath)

  /** See [[DederToolingClient.onServerExit]]. */
  def onServerExit(onExit: () => Unit): Unit = client.onServerExit(onExit)

  // ---- view models ----

  def modules(): Seq[ApiModule] =
    client.modulesList().map(m => ApiModule(m.id, m.`type`, m.moduleDeps.size))

  def tasks(): Seq[ApiTask] =
    client
      .tasksList()
      .map(t => ApiTask(t.name, t.description, t.singleton, t.supportedModuleTypes))
      .distinctBy(_.name)
      .sortBy(_.name)

  def overview(): StatsOverview = {
    val info = client.serverInfo()
    StatsOverview(info.requestsServed, info.requestErrors, info.uptimeMillis / 1000)
  }

  def currentRequests(): Seq[ApiRequestStatus] =
    client.requestsList().map { r =>
      ApiRequestStatus(
        requestId = r.requestId,
        caller = r.caller.toUpperCase,
        taskName = r.task,
        moduleIds = r.moduleIds,
        startTimeMs = r.startTime.toEpochMilli,
        state = r.state match {
          case RequestState.QUEUED          => ApiRequestState.Queued
          case RequestState.ACQUIRING_LOCKS => ApiRequestState.AcquiringLocks
          case RequestState.EXECUTING       => ApiRequestState.Executing
          case _                            => ApiRequestState.Unknown
        },
        lockProgress = r.lockProgress.map(l => ApiLockProgress(l.acquired, l.total, l.blockingOn, l.heldBy)),
        taskProgress = r.stageProgress.map(s =>
          ApiTaskStageProgress(
            s.currentStage,
            s.totalStages,
            s.completed.size,
            s.failed.size,
            s.skipped.size,
            s.running.size,
            s.pending.size
          )
        )
      )
    }

  def history(): Seq[ApiHistoryEntry] =
    historyRequests().map { r =>
      ApiHistoryEntry(
        requestId = r.requestId,
        caller = r.caller.toUpperCase,
        taskName = r.task,
        moduleIds = r.moduleIds,
        startTimeMs = r.startTime.toEpochMilli,
        durationMs = r.finished.map(_.durationMillis).getOrElse(0L),
        success = r.finished.exists(_.success),
        cancelled = r.finished.exists(_.cancelled.contains(true))
      )
    }

  /** Aggregates per task, computed from the recent history. */
  def taskAggregates(): Seq[ApiTaskAggregate] =
    historyRequests().groupBy(_.task).toSeq.map { (task, requests) =>
      val durations = requests.map(_.finished.map(_.durationMillis).getOrElse(0L))
      val longestModuleId = requests.flatMap(moduleTimes).groupMapReduce(_._1)(_._2)(_ + _).maxByOption(_._2).map(_._1)
      ApiTaskAggregate(
        taskName = task,
        invocations = requests.size.toLong,
        errors = requests.count(isFailed).toLong,
        totalTimeMs = durations.sum,
        avgTimeMs = if durations.isEmpty then 0 else durations.sum / durations.size,
        minTimeMs = if durations.isEmpty then 0 else durations.min,
        maxTimeMs = if durations.isEmpty then 0 else durations.max,
        longestModuleId = longestModuleId.getOrElse("")
      )
    }

  /** How long each module's task took in a request. The request's own duration also covers the tasks its targets
    * depend on, and is shared by all its modules, so it only stands in for one module when the server did not report
    * them.
    */
  private def moduleTimes(request: Request): Map[String, Long] = {
    val reported = request.finished.toSeq.flatMap(_.outcomes).flatMap(o => o.durationMillis.map(o.moduleId -> _)).toMap
    if reported.nonEmpty then reported
    else if request.moduleIds.size == 1 then Map(request.moduleIds.head -> request.finished.map(_.durationMillis).getOrElse(0L))
    else Map.empty
  }

  /** Failed requests per task and modules, computed from the recent history. */
  def errorSummary(): Seq[ApiErrorSummaryEntry] =
    historyRequests()
      .filter(isFailed)
      .groupBy(r => (r.task, r.moduleIds.sorted))
      .toSeq
      .map { case ((task, moduleIds), failures) => ApiErrorSummaryEntry(task, moduleIds, failures.size.toLong) }
      .sortBy(-_.errorCount)

  def serverInfo(): ApiServerInfo = {
    val info = client.serverInfo()
    val plugins = client.pluginsList()
    val moduleCount = if info.projectLoaded then client.modulesList().size else 0
    val mb = 1024L * 1024L
    ApiServerInfo(
      dederVersion = info.serverVersion,
      jdkVersion = info.jvm.javaVersion,
      jdkVendor = info.jvm.javaVendor,
      osName = info.jvm.osName,
      osArch = info.jvm.osArch,
      processors = info.jvm.processors,
      maxHeapMB = info.jvm.heapMaxBytes / mb,
      usedHeapMB = info.jvm.heapUsedBytes / mb,
      uptimeSecs = info.uptimeMillis / 1000,
      moduleCount = moduleCount,
      pluginCount = plugins.size,
      projectRoot = info.projectRoot,
      plugins = plugins.map(p => ApiPluginInfo(p.id, p.tasks.size, p.tasks))
    )
  }

  /** Cancelled requests are not failures. */
  private def isFailed(request: Request): Boolean =
    !request.finished.exists(f => f.success || f.cancelled.contains(true))

  private def historyRequests(): Seq[Request] =
    client.requestsHistory()

  // ---- runs started from the dashboard ----

  private final case class StartedRun(requestId: String, task: String, moduleIds: Seq[String], startTimeMs: Long)
  private final class RunOutput {
    val text = new StringBuilder
    var next = 0L
    val processes = scala.collection.mutable.ListBuffer.empty[ProcessCommand]
    var processResult = Option.empty[(ProcessResult, Long)]
  }

  private val startedRuns = new java.util.concurrent.ConcurrentLinkedDeque[StartedRun]()
  private val runOutputs = new ConcurrentHashMap[String, RunOutput]()

  /** Starts a task, returns its request id. */
  def runTask(task: String, moduleIds: Seq[String]): String = {
    val requestId = client.tasksRun(task, moduleIds).requestId
    startedRuns.addFirst(StartedRun(requestId, task, moduleIds, System.currentTimeMillis()))
    requestId
  }

  def cancel(requestId: String): Boolean =
    client.requestsCancel(requestId).cancelled

  /** The processes that a [[ProcessReady]] run wants to be run in the terminal. */
  def processes(execId: String): Seq[ProcessCommand] =
    Option(runOutputs.get(execId)).toSeq.flatMap(o => o.synchronized(o.processes.toSeq))

  /** Records how a run's processes ended, which decides the status of the run. */
  def processesFinished(execId: String, result: ProcessResult): Unit =
    Option(runOutputs.get(execId)).foreach { o =>
      o.synchronized { o.processResult = Some((result, System.currentTimeMillis())) }
    }

  /** The runs started from this dashboard, newest first, with their output so far. */
  def runs(): Seq[ApiExecEntry] =
    startedRuns.asScala.toSeq.map { run =>
      val req = client.requestsGet(run.requestId)
      val output = runOutputs.computeIfAbsent(run.requestId, _ => new RunOutput)
      val (hasProcesses, processResult) = output.synchronized {
        val page = client.requestsOutput(run.requestId, Some(output.next))
        page.entries.flatMap(formatEntry).foreach(line => output.text.append(line).append('\n'))
        page.entries.foreach {
          case p: RunSubprocess => output.processes += ProcessCommand(p.command, p.env)
          case _                =>
        }
        output.next = page.next
        (output.processes.nonEmpty, output.processResult)
      }
      val status = req.finished match {
        case Some(f) if f.success => if hasProcesses then processStatus(processResult.map(_._1)) else "SUCCESS"
        case Some(f) if f.cancelled.contains(true) => "CANCELLED"
        case Some(_)              => "FAILURE"
        case None                 => if req.state == RequestState.QUEUED then "PENDING" else "RUNNING"
      }
      ApiExecEntry(
        execId = run.requestId,
        taskName = run.task,
        moduleIds = run.moduleIds,
        startTimeMs = run.startTimeMs,
        endTimeMs = processResult.map(_._2).orElse(req.finished.map(f => req.startTime.toEpochMilli + f.durationMillis)),
        status = status,
        output = output.synchronized(output.text.toString),
        error = req.finished.flatMap(_.error).orElse(processResult.flatMap(r => processError(r._1))),
        requestId = Some(run.requestId),
        renderedSummary = req.finished.flatMap(_.summary)
      )
    }
}

object DederApi {

  /** Status of a run whose task is done, but the processes it wants to run have not been run yet. */
  val ProcessReady = "READY"

  def processStatus(result: Option[ProcessResult]): String = result match {
    case None                            => ProcessReady
    case Some(ProcessResult.Exited(0))   => "SUCCESS"
    case Some(ProcessResult.Interrupted) => "CANCELLED"
    case Some(_)                         => "FAILURE"
  }

  private def processError(result: ProcessResult): Option[String] = result match {
    case ProcessResult.Exited(0)         => None
    case ProcessResult.Exited(code)      => Some(s"The process exited with code $code")
    case ProcessResult.Interrupted       => None
    case ProcessResult.NotStarted(error) => Some(s"Could not start the process: $error")
  }

  /** A readable line for an output entry, e.g. `[INFO] [app] Compiling 3 files`. Noisy and unknown kinds are skipped. */
  def formatEntry(entry: OutputEntry): Option[String] = entry match {
    case e: Output => Some(e.text)
    case e: Log =>
      val module = moduleLabel(e.moduleId)
      Some(s"[${e.level}] $module${e.message}")
    case e: CompileDiagnostic =>
      val module = moduleLabel(Some(e.moduleId))
      val location = Seq(e.path, e.line.map(_.toString), e.column.map(_.toString)).flatten.mkString(":")
      Some(s"[${e.severity}] $module$location ${e.message}")
    case e: CompileFinished =>
      val module = moduleLabel(Some(e.moduleId))
      Some(s"[INFO] ${module}compiled: ${e.errors} errors, ${e.warnings} warnings")
    case _: RunSubprocess => Some("[INFO] The process runs in the terminal, its output is not kept here")
    case _                => None
  }

  private def moduleLabel(moduleId: Option[String]): String =
    moduleId.map(m => s"[$m] ").getOrElse("")
}
