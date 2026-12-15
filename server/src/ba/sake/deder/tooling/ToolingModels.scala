package ba.sake.deder.tooling

import ba.sake.tupson.{Json, JsonRW, discriminator, fallback}

/* Wire types of the Deder Tooling Protocol, see docs/content/reference/tooling-protocol.md.
 *
 * The JSON Schemas in tooling-protocol/ define the protocol; these types must match them (ToolingSchemaSuite checks).
 * They are written for the protocol, not reused from server internals, so internals can change freely.
 * Compatibility: only add fields, as Option (old clients ignore them, missing ones decode as None). Never remove or
 * rename a field, or change its type. Every field is written, null when absent; collections are never null.
 */

// ---- params ----

case class TasksListParams(moduleId: Option[String] = None) derives JsonRW
/** A method call of the Deder Tooling Protocol: the request's `method` and its `params`. Case names are the method
  * names. Methods without params ignore any sent; params whose fields are all optional may be left out.
  */
@discriminator("method")
enum ToolingCall derives JsonRW {
  case `server/info`
  case `modules/list`
  case `tasks/list`(params: TasksListParams = TasksListParams())
  case `tasks/plan`(params: TasksPlanParams)
  case `tasks/run`(params: TasksRunParams)
  case `requests/list`
  case `requests/get`(params: RequestIdParams)
  case `requests/history`(params: RequestsHistoryParams = RequestsHistoryParams())
  case `requests/output`(params: RequestsOutputParams)
  case `requests/cancel`(params: RequestIdParams)
  case `stats/tasks`
  case `caches/list`
  case `caches/purge`
  case `plugins/list`

  /** Any other method: answered with "method not found". */
  @fallback case Unknown(method: String)
}

case class TasksPlanParams(task: String, moduleIds: Seq[String] = Seq.empty) derives JsonRW
case class TasksRunParams(task: String, moduleIds: Seq[String] = Seq.empty, args: Seq[String] = Seq.empty)
    derives JsonRW
case class RequestIdParams(requestId: String) derives JsonRW
case class RequestsHistoryParams(limit: Option[Int] = None) derives JsonRW
case class RequestsOutputParams(requestId: String, from: Option[Long]) derives JsonRW

// ---- results ----

case class JvmInfoDto(
    javaVersion: String,
    javaVendor: String,
    osName: String,
    osArch: String,
    processors: Int,
    heapUsedBytes: Long,
    heapMaxBytes: Long
) derives JsonRW

case class ServerInfoDto(
    serverVersion: String,
    protocolVersion: String,
    projectRoot: String,
    pid: Long,
    startTime: String,
    uptimeMillis: Long,
    requestsServed: Long,
    requestErrors: Long,
    projectLoaded: Boolean,
    configError: Option[String],
    jvm: JvmInfoDto
) derives JsonRW

case class ModuleDto(
    id: String,
    `type`: String,
    root: String,
    moduleDeps: Seq[String],
    scalaVersion: Option[String],
    scalaJsVersion: Option[String],
    scalaNativeVersion: Option[String]
) derives JsonRW

case class TaskDto(
    name: String,
    description: String,
    category: String,
    kind: String,
    supportedModuleTypes: Seq[String],
    singleton: Boolean,
    plugin: Option[String]
) derives JsonRW

case class PlanDto(stages: Seq[Seq[String]]) derives JsonRW

case class RunResultDto(requestId: String) derives JsonRW

case class LockProgressDto(acquired: Int, total: Int, blockingOn: Option[String], heldBy: Option[String])
    derives JsonRW

case class StageProgressDto(
    currentStage: Int,
    totalStages: Int,
    completed: Seq[String],
    failed: Seq[String],
    skipped: Seq[String],
    running: Seq[String],
    pending: Seq[String]
) derives JsonRW

case class OutcomeDto(moduleId: String, success: Boolean, error: Option[String], fromCache: Boolean) derives JsonRW

case class FinishedDto(
    durationMillis: Long,
    success: Boolean,
    error: Option[String],
    outcomes: Seq[OutcomeDto],
    summary: Option[String]
) derives JsonRW

case class RequestDto(
    requestId: String,
    caller: String,
    task: String,
    moduleIds: Seq[String],
    startTime: String,
    state: String,
    lockProgress: Option[LockProgressDto],
    stageProgress: Option[StageProgressDto],
    finished: Option[FinishedDto]
) derives JsonRW

case class OutputPageDto(entries: Seq[OutputEntry], next: Long, finished: Boolean, truncated: Boolean) derives JsonRW

case class CancelResultDto(cancelled: Boolean) derives JsonRW

case class DurationStatsDto(min: Long, max: Long, mean: Long, p50: Long, p95: Long, p99: Long) derives JsonRW

case class TaskStatsDto(
    task: String,
    executions: Long,
    cacheHits: Long,
    errors: Long,
    lastError: Option[String],
    durationMillis: DurationStatsDto
) derives JsonRW

case class CacheDto(
    name: String,
    estimatedSize: Long,
    hits: Long,
    misses: Long,
    hitRate: Double,
    evictions: Long
) derives JsonRW

case class PurgeResultDto(cachesCleared: Int, historyEntriesRemoved: Int) derives JsonRW

case class PluginDto(id: String, loaded: Boolean, error: Option[String], tasks: Seq[String]) derives JsonRW

/** One entry of a request's output (`requests/output`). The case names are the wire `kind`s, and the names of their
  * schemas. `seq` is the entry's position in the request's output; `time` is when it happened (ISO-8601).
  */
@discriminator("kind")
enum OutputEntry derives JsonRW {
  case Output(seq: Long, time: String, text: String)
  case Log(seq: Long, time: String, level: String, moduleId: Option[String], message: String)
  case TaskProgress(seq: Long, time: String, moduleId: String, task: String, progress: Long, total: Long)
  case CompileStarted(seq: Long, time: String, moduleId: String, files: Seq[String])
  case CompileDiagnostic(
      seq: Long,
      time: String,
      moduleId: String,
      severity: String,
      path: Option[String],
      line: Option[Long],
      column: Option[Long],
      message: String
  )
  case CompileFinished(seq: Long, time: String, moduleId: String, errors: Long, warnings: Long)
  case RunSubprocess(seq: Long, time: String, command: Seq[String], env: Map[String, String], watch: Boolean)
  case RequestFinished(seq: Long, time: String, success: Boolean)
}
