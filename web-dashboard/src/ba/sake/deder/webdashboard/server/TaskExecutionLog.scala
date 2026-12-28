package ba.sake.deder.webdashboard.server

import java.time.Instant

enum ExecStatus:
  case PENDING, RUNNING, SUCCESS, FAILURE, CANCELLED

  def isActive: Boolean = this == PENDING || this == RUNNING

/** Per-module outcome of a web-triggered task execution. */
case class ExecModuleOutcome(
    moduleId: String,
    success: Boolean,
    error: Option[String],
    fromCache: Boolean
)

case class ExecEntry(
    execId: String,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant,
    endTime: Option[Instant],
    status: ExecStatus,
    output: String,
    outcomes: Seq[ExecModuleOutcome],
    renderedSummary: Option[String],
    error: Option[String],
    requestId: Option[String],
    /** The process the task asked for (e.g. `run`), once it is started. */
    pid: Option[Long] = None
)

class TaskExecutionLog(maxEntries: Int):
  private val lock = new Object()
  // oldest first
  private var entries = Vector.empty[ExecEntry]

  def add(entry: ExecEntry): Unit = lock.synchronized {
    entries = entries ++ Seq(entry)
    // remove the oldest entries if we exceed maxEntries, but keep the active ones: a running app must stay stoppable
    val evicted = entries.filterNot(_.status.isActive).take(entries.size - maxEntries).map(_.execId).toSet
    if evicted.nonEmpty then entries = entries.filterNot(e => evicted(e.execId))
  }

  def get(execId: String): Option[ExecEntry] = lock.synchronized {
    entries.find(_.execId == execId)
  }

  /** The last `limit` entries and all active ones, newest first. */
  def recent(limit: Int = 50): Seq[ExecEntry] = lock.synchronized {
    entries.reverse.zipWithIndex.collect { case (e, i) if i < limit || e.status.isActive => e }
  }

  def update(execId: String)(fn: ExecEntry => ExecEntry): Unit = lock.synchronized {
    entries = entries.map(e => if e.execId == execId then fn(e) else e)
  }
