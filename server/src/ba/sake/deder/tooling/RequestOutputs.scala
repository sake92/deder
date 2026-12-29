package ba.sake.deder.tooling

import java.time.Instant
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue}
import scala.collection.immutable.VectorMap
import scala.collection.mutable
import scala.jdk.OptionConverters.*
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.core.{DederGlobals, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.tooling.generated.models as dtp
import ba.sake.deder.zinc.DiagnosticConversion

/** Output and events of recent requests, from every caller, for `requests/output` of the Deder Tooling Protocol.
  *
  * Requests in flight keep up to `maxEntries` entries (older ones are dropped). Of finished requests, only the
  * `maxFinishedRequests` most recent keep their output.
  */
final class RequestOutputs(maxFinishedRequests: Int, maxEntries: Int) {

  private final class Buffer {
    var processRequested = false
    val entries = mutable.ArrayDeque.empty[dtp.OutputEntry]
    var nextSeq = 0L
    var finished = false
  }

  private val buffers = new ConcurrentHashMap[String, Buffer]()
  private val finishedOrder = new ConcurrentLinkedQueue[String]()

  /** Wraps `logger` so everything it receives is also kept for `requestId`. Wrapping an already capturing logger
    * replaces its request id, e.g. for watch re-runs, which reuse the logger under a new request id.
    */
  def capture(requestId: String, logger: ServerNotificationsLogger): ServerNotificationsLogger =
    logger match {
      case c: CapturingNotificationsLogger if c.requestId == requestId => c
      case c: CapturingNotificationsLogger => new CapturingNotificationsLogger(requestId, this, c.delegate)
      case other                           => new CapturingNotificationsLogger(requestId, this, other)
    }

  def append(requestId: String, notification: ServerNotification): Unit = {
    val buffer = buffers.computeIfAbsent(requestId, _ => new Buffer)
    buffer.synchronized {
      if notification.isInstanceOf[ServerNotification.RunSubprocess] then buffer.processRequested = true
      if !buffer.finished || notification.isInstanceOf[ServerNotification.RequestFinished] then
        RequestOutputs.toEntry(notification, buffer.nextSeq).foreach { entry =>
          buffer.entries.append(entry)
          buffer.nextSeq += 1
          while buffer.entries.size > maxEntries do buffer.entries.removeHead()
        }
    }
  }

  /** Whether the request asked its caller to run a process, e.g. `run`. */
  def isProcessRequested(requestId: String): Boolean =
    Option(buffers.get(requestId)).exists(b => b.synchronized(b.processRequested))

  /** Marks the request as done: no more entries will come. Idempotent. */
  def finish(requestId: String): Unit = {
    val buffer = buffers.computeIfAbsent(requestId, _ => new Buffer)
    val newlyFinished = buffer.synchronized {
      val was = buffer.finished
      buffer.finished = true
      !was
    }
    if newlyFinished then {
      finishedOrder.add(requestId)
      while finishedOrder.size > maxFinishedRequests do
        Option(finishedOrder.poll()).foreach(buffers.remove)
    }
  }

  /** Entries from position `from` on, or None if nothing is kept for the request. */
  def read(requestId: String, from: Long): Option[RequestOutputs.Page] =
    Option(buffers.get(requestId)).map { buffer =>
      buffer.synchronized {
        val firstKept = buffer.nextSeq - buffer.entries.size
        val start = math.max(from, firstKept)
        val entries = buffer.entries.drop((start - firstKept).toInt).toSeq
        RequestOutputs.Page(entries, buffer.nextSeq, buffer.finished, truncated = from < firstKept)
      }
    }
}

object RequestOutputs {

  final case class Page(entries: Seq[dtp.OutputEntry], next: Long, finished: Boolean, truncated: Boolean)

  /** The output entry for a notification. */
  private[tooling] def toEntry(notification: ServerNotification, seq: Long): Option[dtp.OutputEntry] = {
    import ServerNotification.*
    val now = Instant.now()
    notification match {
      case Output(text) => Some(dtp.Output(seq, now, text))
      case Log(level, timestamp, message, moduleId, _) =>
        Some(dtp.Log(seq, timestamp, dtp.LogLevel.valueOf(level.toString), message, moduleId))
      case TaskProgress(moduleId, taskName, progress, total) =>
        Some(dtp.TaskProgress(seq, now, moduleId, taskName, progress, total))
      case CompileStarted(moduleId, files) =>
        Some(dtp.CompileStarted(seq, now, moduleId, files.map(relativize)))
      case CompileDiagnostic(moduleId, problem) =>
        val pos = problem.position()
        val severity = problem.severity() match {
          case xsbti.Severity.Error => dtp.Severity.ERROR
          case xsbti.Severity.Warn  => dtp.Severity.WARNING
          case xsbti.Severity.Info  => dtp.Severity.INFO
        }
        Some(
          dtp.CompileDiagnostic(
            seq,
            now,
            moduleId,
            severity,
            message = DiagnosticConversion.withoutColors(problem.message()),
            path = diagnosticPath(pos),
            line = pos.line().toScala.map(_.longValue),
            column = pos.pointer().toScala.map(_.longValue + 1)
          )
        )
      case CompileFinished(moduleId, errors, warnings) =>
        Some(dtp.CompileFinished(seq, now, moduleId, errors, warnings))
      case CompileFailed(moduleId, errors, warnings) =>
        Some(dtp.CompileFinished(seq, now, moduleId, errors, warnings))
      case RunSubprocess(cmd, envVars, watch) =>
        Some(dtp.RunSubprocess(seq, now, watch, cmd, VectorMap.from(envVars.toSeq.sortBy(_._1))))
      case RequestFinished(success) => Some(dtp.RequestFinished(seq, now, success))
    }
  }

  /** Like the CLI: the source file, which is absolute. `sourcePath` can be a relocatable Zinc path like
    * `${PROJECT_ROOT}/src/A.scala`, which is not.
    */
  private def diagnosticPath(pos: xsbti.Position): Option[String] =
    pos.sourceFile().toScala.map(f => relativize(os.Path(f.toPath.toAbsolutePath))).orElse {
      pos.sourcePath().toScala.map(_.stripPrefix("${PROJECT_ROOT}/"))
    }

  private def relativize(path: os.Path): String =
    if path.startsWith(DederGlobals.projectRootDir) then path.relativeTo(DederGlobals.projectRootDir).toString
    else path.toString
}

/** Forwards to `delegate` and keeps a copy of every notification for `requestId`. */
final class CapturingNotificationsLogger(
    val requestId: String,
    outputs: RequestOutputs,
    val delegate: ServerNotificationsLogger
) extends ServerNotificationsLogger(_ => ())
    with StrictLogging {
  override def add(serverNotification: ServerNotification): Unit = {
    // keeping output for tools must never break the build that produces it
    try outputs.append(requestId, serverNotification)
    catch {
      case NonFatal(e) => logger.warn(s"Could not keep output of request $requestId for the Tooling Protocol", e)
    }
    delegate.add(serverNotification)
  }
}
