package ba.sake.deder.tuidashboard.model

import ba.sake.tupson.*

case class ApiModule(id: String, `type`: String, deps: Int) derives JsonRW

/** A task; `singleton` ones run on one module at a time. No `supportedModuleTypes` means all types. */
case class ApiTask(name: String, description: String = "", singleton: Boolean = false, supportedModuleTypes: Seq[String] = Seq.empty) derives JsonRW {
  def supports(module: ApiModule): Boolean = supportedModuleTypes.isEmpty || supportedModuleTypes.contains(module.`type`)
}

case class StatsOverview(totalRequestsServed: Long, totalErrors: Long, uptimeSecs: Long) derives JsonRW
case class ApiHistoryEntry(requestId: String, caller: String, taskName: String, moduleIds: Seq[String], startTimeMs: Long, durationMs: Long, success: Boolean, cancelled: Boolean = false) derives JsonRW

enum ApiRequestState(val label: String) derives JsonRW:
  case Queued extends ApiRequestState("QUEUED")
  case AcquiringLocks extends ApiRequestState("ACQUIRING_LOCKS")
  case Executing extends ApiRequestState("EXECUTING")
  case Unknown extends ApiRequestState("UNKNOWN")

case class ApiLockProgress(acquired: Int, total: Int, blockingOn: Option[String], heldBy: Option[String]) derives JsonRW

case class ApiTaskStageProgress(currentStage: Int, totalStages: Int, completed: Int, failed: Int, skipped: Int, running: Int, pending: Int) derives JsonRW

case class ApiRequestStatus(requestId: String, caller: String, taskName: String, moduleIds: Seq[String], startTimeMs: Long, state: ApiRequestState, lockProgress: Option[ApiLockProgress], taskProgress: Option[ApiTaskStageProgress]) derives JsonRW

case class ApiTaskAggregate(
  taskName: String,
  invocations: Long,
  errors: Long,
  totalTimeMs: Long,
  avgTimeMs: Long,
  minTimeMs: Long,
  maxTimeMs: Long,
  longestModuleId: String
) derives JsonRW

case class ApiErrorSummaryEntry(
  taskName: String,
  moduleIds: Seq[String],
  errorCount: Long
) derives JsonRW

case class ApiPluginInfo(id: String, taskCount: Int, taskNames: Seq[String]) derives JsonRW

case class ApiServerInfo(
  dederVersion: String,
  jdkVersion: String,
  jdkVendor: String,
  osName: String,
  osArch: String,
  processors: Int,
  maxHeapMB: Long,
  usedHeapMB: Long,
  uptimeSecs: Long,
  moduleCount: Int,
  pluginCount: Int,
  projectRoot: String,
  plugins: Seq[ApiPluginInfo]
) derives JsonRW

// --- Task runner API types ---

/** A process that a task wants its caller to run, e.g. the app for `run`. */
case class ProcessCommand(command: Seq[String], env: Map[String, String])

enum ProcessResult {
  case Exited(code: Int)
  case Interrupted
  case NotStarted(error: String)
}

case class ApiExecEntry(
    execId: String,
    taskName: String,
    moduleIds: Seq[String],
    startTimeMs: Long,
    endTimeMs: Option[Long],
    status: String,
    output: String,
    error: Option[String],
    requestId: Option[String] = None,
    renderedSummary: Option[String] = None
) derives JsonRW {
  def isActive: Boolean = status == "RUNNING" || status == "PENDING"
}
