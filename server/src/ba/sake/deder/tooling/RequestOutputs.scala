package ba.sake.deder.tooling

import java.time.Instant
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue}
import scala.collection.immutable.VectorMap
import scala.collection.mutable
import scala.jdk.OptionConverters.*
import ba.sake.tupson.Json
import ba.sake.deder.{DederGlobals, ServerNotification, ServerNotificationsLogger}

/** Output and events of recent requests, from every caller, for `requests/output` of the Deder Tooling Protocol.
  *
  * Requests in flight keep up to `maxEntries` entries (older ones are dropped). Of finished requests, only the
  * `maxFinishedRequests` most recent keep their output.
  */
final class RequestOutputs(maxFinishedRequests: Int, maxEntries: Int) {

  private final class Buffer {
    val entries = mutable.ArrayDeque.empty[Json]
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
      if !buffer.finished || notification.isInstanceOf[ServerNotification.RequestFinished] then
        RequestOutputs.toEntry(notification, buffer.nextSeq).foreach { entry =>
          buffer.entries.append(entry)
          buffer.nextSeq += 1
          while buffer.entries.size > maxEntries do buffer.entries.removeHead()
        }
    }
  }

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

  final case class Page(entries: Seq[Json], next: Long, finished: Boolean, truncated: Boolean)

  private def str(s: String): Json = Json.Str(s)
  private def num(n: Long): Json = Json.Num(n.toString)

  /** The output entry for a notification. Optional fields are left out instead of written as null. */
  private[tooling] def toEntry(notification: ServerNotification, seq: Long): Option[Json] = {
    import ServerNotification.*
    def entry(kind: String, time: Instant, fields: (String, Option[Json])*): Json =
      Json.Obj(
        VectorMap("seq" -> num(seq), "time" -> str(time.toString), "kind" -> str(kind)) ++
          fields.collect { case (k, Some(v)) => k -> v }
      )
    val now = Instant.now()
    notification match {
      case Output(text) => Some(entry("output", now, "text" -> Some(str(text))))
      case Log(level, timestamp, message, moduleId, _) =>
        Some(
          entry(
            "log",
            timestamp,
            "level" -> Some(str(level.toString)),
            "moduleId" -> moduleId.map(str),
            "message" -> Some(str(message))
          )
        )
      case TaskProgress(moduleId, taskName, progress, total) =>
        Some(
          entry(
            "taskProgress",
            now,
            "moduleId" -> Some(str(moduleId)),
            "task" -> Some(str(taskName)),
            "progress" -> Some(num(progress)),
            "total" -> Some(num(total))
          )
        )
      case CompileStarted(moduleId, files) =>
        Some(
          entry(
            "compileStarted",
            now,
            "moduleId" -> Some(str(moduleId)),
            "files" -> Some(Json.Arr(files.map(f => str(relativize(f))).toVector))
          )
        )
      case CompileDiagnostic(moduleId, problem) =>
        val pos = problem.position()
        Some(
          entry(
            "compileDiagnostic",
            now,
            "moduleId" -> Some(str(moduleId)),
            "severity" -> Some(str(problem.severity().toString.toUpperCase match {
              case "WARN" => "WARNING"
              case other  => other
            })),
            "path" -> pos.sourcePath().toScala.map(p => str(relativize(os.Path(p)))),
            "line" -> pos.line().toScala.map(l => num(l.longValue)),
            "column" -> pos.pointer().toScala.map(c => num(c.longValue + 1)),
            "message" -> Some(str(problem.message()))
          )
        )
      case CompileFinished(moduleId, errors, warnings) =>
        Some(
          entry("compileFinished", now, "moduleId" -> Some(str(moduleId)), "errors" -> Some(num(errors)), "warnings" -> Some(num(warnings)))
        )
      case CompileFailed(moduleId, errors, warnings) =>
        Some(
          entry("compileFinished", now, "moduleId" -> Some(str(moduleId)), "errors" -> Some(num(errors)), "warnings" -> Some(num(warnings)))
        )
      case RunSubprocess(cmd, envVars, watch) =>
        Some(
          entry(
            "runSubprocess",
            now,
            "command" -> Some(Json.Arr(cmd.map(str).toVector)),
            "env" -> Some(Json.Obj(VectorMap.from(envVars.toSeq.sortBy(_._1).map((k, v) => k -> str(v))))),
            "watch" -> Some(Json.Bool(watch))
          )
        )
      case RequestFinished(success) => Some(entry("requestFinished", now, "success" -> Some(Json.Bool(success))))
    }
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
) extends ServerNotificationsLogger(_ => ()) {
  override def add(serverNotification: ServerNotification): Unit = {
    outputs.append(requestId, serverNotification)
    delegate.add(serverNotification)
  }
}
