package ba.sake.deder.tasks

import java.time.{Duration, Instant}
import ba.sake.tupson.JsonRW
import ba.sake.deder.core.*

enum CallerType:
  case Cli, Bsp, Plugin, Tooling

case class LiveRequest(
    requestId: String,
    caller: CallerType,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant
)

case class CompletedRequest(
    requestId: String,
    caller: CallerType,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant,
    duration: Duration,
    success: Boolean,
    error: Option[String],
    outcomes: Seq[TaskInvokeOutcome] = Seq.empty, // one per module the task ran for, when known
    cancelled: Boolean = false // cancelled (e.g. Ctrl-C) rather than failed; success is false then
)

case class DurationDistribution(
    count: Long,
    min: Duration,
    max: Duration,
    mean: Duration,
    p50: Duration,
    p95: Duration,
    p99: Duration
)

case class TaskStats(
    executions: Long,
    cacheHits: Long,
    errors: Long,
    lastError: Option[String],
    duration: DurationDistribution
)

case class LoadedPluginInfo(
    id: String,
    taskNames: Seq[String],
    error: Option[String] = None
) derives JsonRW

enum RequestState:
  case QUEUED           // request received, not yet acquiring locks
  case ACQUIRING_LOCKS  // in the lock acquisition loop
  case EXECUTING        // locks acquired, tasks running
  case COMPLETED        // done (then moves to recentHistory)

case class LockProgress(
    acquired: Int,                 // locks acquired so far (0..total)
    total: Int,                    // total locks needed
    blockingOn: Option[String],    // TaskInstance id we're currently waiting on (e.g. "foo.compile")
    heldBy: Option[String]         // requestId that holds the blocking lock (if any)
)

// The names come from the time when tasks ran in stages, and are kept because the Tooling Protocol has them.
case class TaskStageProgress(
    currentStage: Int,        // finished tasks (completed, failed or skipped)
    totalStages: Int,         // all tasks
    completed: Seq[String],   // TaskInstance ids
    failed: Seq[String],
    skipped: Seq[String],
    running: Seq[String],     // currently executing
    pending: Seq[String]      // not yet started
)

case class RequestStatus(
    requestId: String,
    caller: CallerType,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant,
    state: RequestState,
    lockProgress: Option[LockProgress],    // set during ACQUIRING_LOCKS
    taskProgress: Option[TaskStageProgress] // set during EXECUTING
)

trait DederProjectInternals:
  /** Currently executing top-level requests (CLI or BSP). */
  def currentRequests: Seq[LiveRequest]

  /** Last N completed requests, most recent first. Bounded. */
  def recentHistory: Seq[CompletedRequest]

  /** Per-task aggregated stats for server process lifetime. */
  def taskStats(taskName: String): Option[TaskStats]
  def allTaskStats: Seq[(String, TaskStats)]

  /** Lifetime counters across all callers and tasks. */
  def totalRequestsServed: Long
  def totalErrors: Long

  /** Currently loaded plugins and their registered tasks. */
  def loadedPlugins: Seq[LoadedPluginInfo]

  /** Per-cache stats keyed by cache identifier.
   *  Keys: "dep-resolver", "zinc-compilers", "zinc-setup:<version>",
   *        "test-classloaders"
   */
  def inMemoryCachesStats: Map[String, InMemCacheStats]

  /** Server metadata. */
  def serverUptime: Duration

  /** Cancel an in-flight request by its requestId.
    * Returns true if the request was found and cancellation was triggered.
    * Returns false if the requestId is unknown or already completed. */
  def cancelRequest(requestId: String): Boolean

  /** Rich status snapshot for a single in-flight request, or None if not found. */
  def requestStatus(requestId: String): Option[RequestStatus]

  /** Rich status snapshots for all in-flight requests. */
  def allRequestStatuses: Seq[RequestStatus]

  /** Purges all registered in-memory caches (Scaffeine caches, internals history, completed
    * BSP in-flight compilation entries) and suggests a GC to the JVM.
    * Waits up to 10s for in-flight requests to drain; returns a zeroed result if busy. */
  def purgeInMemoryCaches(): PurgeCachesResult

case class PurgeCachesResult(
    cachesCleared: Int,
    bspEntriesRemoved: Int,
    historyEntriesRemoved: Int,
    gcSuggested: Boolean
)

/** Per-module outcome of a dynamic task invocation via [[DederProjectInternals.invoke]].
  * @param durationMillis how long the module's task took, without its dependencies; None when it did not run
  */
case class TaskInvokeOutcome(
    moduleId: String,
    success: Boolean,
    error: Option[String],
    fromCache: Boolean,
    durationMillis: Option[Long] = None
) derives JsonRW

object TaskInvokeOutcome {

  /** @param durations by task instance id, see [[TasksExecutor.Results]] */
  def fromResults(
      results: Seq[TaskExecResult],
      durations: Map[String, Duration] = Map.empty
  ): Seq[TaskInvokeOutcome] = results.map { result =>
    val outcome = result match {
      case TaskExecResult.Success(ti, value, _, fromCache) =>
        val ok = ti.task.isResultSuccessfulUnsafe(value)
        TaskInvokeOutcome(
          ti.moduleId,
          success = ok,
          Option.when(!ok)(TaskExecResult.unsuccessfulResultError(value)),
          fromCache
        )
      case TaskExecResult.Failure(ti, error, _, _, _) =>
        TaskInvokeOutcome(ti.moduleId, success = false, Some(error), fromCache = false)
      case TaskExecResult.Skipped(ti, because) =>
        TaskInvokeOutcome(
          ti.moduleId,
          success = false,
          Some(TaskExecResult.skipReason(because)),
          fromCache = false
        )
      case TaskExecResult.Cancelled(ti, message) =>
        TaskInvokeOutcome(ti.moduleId, success = false, Some(message), fromCache = false)
    }
    outcome.copy(durationMillis = durations.get(result.taskInstance.id).map(_.toMillis))
  }
}

/** Aggregated result of a dynamic task invocation, including per-module outcomes
  * and a plaintext cross-module summary (same as CLI output).
  *
  * @param error
  *   Set when module or task validation fails before execution begins (e.g., no modules
  *   matched the selectors, task name not found, or singleton task invoked on multiple
  *   modules). When set, `outcomes` is empty and `renderedSummary` is `None`.
  */
case class TaskInvokeResult(
    outcomes: Seq[TaskInvokeOutcome],
    renderedSummary: Option[String],
    error: Option[String]
) derives JsonRW
