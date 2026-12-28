package ba.sake.deder.webdashboard.dtp

import java.time.{Duration, Instant}
import ba.sake.deder.tooling.client.{DederToolingClient, DederToolingException}
import ba.sake.deder.tooling.protocol.models.*

/* The dashboard's view of the Deder server, read over the Deder Tooling Protocol (JSON-RPC 2.0 over
 * `.deder/server-tooling.sock`), see https://sake92.github.io/deder/reference/tooling-protocol.html
 * The protocol models (`ba.sake.deder.tooling.protocol.models`) come from the tooling-client module.
 */

case class LiveRequest(requestId: String, caller: String, taskName: String, moduleIds: Seq[String], startTime: Instant)

case class CompletedRequest(
    requestId: String,
    caller: String,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant,
    duration: Duration,
    success: Boolean,
    error: Option[String],
    moduleDurations: Map[String, Duration] = Map.empty, // how long each module's task took, without its dependencies
    cancelled: Boolean = false // cancelled (e.g. Ctrl-C) rather than failed; success is false then
)

case class RequestStatus(
    requestId: String,
    caller: String,
    taskName: String,
    moduleIds: Seq[String],
    startTime: Instant,
    state: RequestState,
    lockProgress: Option[LockProgress],
    taskProgress: Option[StageProgress]
)

case class LoadedPluginInfo(id: String, taskNames: Seq[String], error: Option[String] = None)

case class InMemCacheStats(hitCount: Long, missCount: Long, hitRate: Double, estimatedSize: Long, evictionCount: Long)

case class PurgeCachesResult(cachesCleared: Int, bspEntriesRemoved: Int, historyEntriesRemoved: Int)

case class TaskInfo(name: String, description: String, category: String, singleton: Boolean, internal: Boolean = false)

/** A module; `typeName` is e.g. `SCALA`, `SCALA_JS_TEST`, `JAVA`; `moduleDeps` are module ids. */
final case class ModuleInfo(
    id: String,
    typeName: String,
    moduleDeps: Seq[String],
    scalaVersion: Option[String],
    scalaJsVersion: Option[String],
    scalaNativeVersion: Option[String]
)

final case class ProjectView(modules: Seq[ModuleInfo])

/** The data the dashboard pages show. [[SocketDederServer]] reads it from the Deder server; tests stub it. */
trait DederServer {
  def serverInfo: ServerInfo
  def serverUptime: Duration = Duration.ofMillis(serverInfo.uptimeMillis)
  def totalRequestsServed: Long = serverInfo.requestsServed
  def totalErrors: Long = serverInfo.requestErrors
  def allRequestStatuses: Seq[RequestStatus]
  def currentRequests: Seq[LiveRequest] =
    allRequestStatuses.map(r => LiveRequest(r.requestId, r.caller, r.taskName, r.moduleIds, r.startTime))
  def recentHistory: Seq[CompletedRequest]
  def loadedPlugins: Seq[LoadedPluginInfo]
  def inMemoryCachesStats: Map[String, InMemCacheStats]
  def cancelRequest(requestId: String): Boolean
  def purgeInMemoryCaches(): PurgeCachesResult
  def project: ProjectView
  def allTasks: Seq[TaskInfo]

  /** Starts a task, returns its request id, or the reason it could not start (e.g. unknown task). */
  def runTask(taskName: String, moduleIds: Seq[String]): Either[String, String]
  def request(requestId: String): Request
  def output(requestId: String, from: Long): OutputPage
}

/** Reads everything over the Deder Tooling Protocol. */
final class SocketDederServer(client: DederToolingClient) extends DederServer {

  def serverInfo: ServerInfo = client.serverInfo()

  def allRequestStatuses: Seq[RequestStatus] =
    client.requestsList().map { r =>
      RequestStatus(
        r.requestId,
        r.caller,
        r.task,
        r.moduleIds,
        r.startTime,
        r.state,
        r.lockProgress,
        r.stageProgress
      )
    }

  def recentHistory: Seq[CompletedRequest] =
    client.requestsHistory().map { r =>
      val f = r.finished
      CompletedRequest(
        r.requestId,
        r.caller,
        r.task,
        r.moduleIds,
        r.startTime,
        Duration.ofMillis(f.map(_.durationMillis).getOrElse(0L)),
        f.exists(_.success),
        f.flatMap(_.error),
        f.toSeq.flatMap(_.outcomes).flatMap(o => o.durationMillis.map(ms => o.moduleId -> Duration.ofMillis(ms))).toMap,
        f.exists(_.cancelled.contains(true))
      )
    }

  def loadedPlugins: Seq[LoadedPluginInfo] =
    client.pluginsList().map(p => LoadedPluginInfo(p.id, p.tasks, p.error))

  def inMemoryCachesStats: Map[String, InMemCacheStats] =
    client
      .cachesList()
      .map(c => c.name -> InMemCacheStats(c.hits, c.misses, c.hitRate, c.estimatedSize, c.evictions))
      .toMap

  def cancelRequest(requestId: String): Boolean =
    client.requestsCancel(requestId).cancelled

  def purgeInMemoryCaches(): PurgeCachesResult = {
    val res = client.cachesPurge()
    PurgeCachesResult(res.cachesCleared, bspEntriesRemoved = 0, res.historyEntriesRemoved)
  }

  def project: ProjectView = {
    val modules = client.modulesList().map { m =>
      val typeName = m.`type`.toUpperCase.replace('-', '_')
      ModuleInfo(m.id, typeName, m.moduleDeps, m.scalaVersion, m.scalaJsVersion, m.scalaNativeVersion)
    }
    ProjectView(modules)
  }

  def allTasks: Seq[TaskInfo] =
    client.tasksList().map(t => TaskInfo(t.name, t.description, t.category, t.singleton))

  def runTask(taskName: String, moduleIds: Seq[String]): Either[String, String] =
    try Right(client.tasksRun(taskName, moduleIds).requestId)
    catch { case e: DederToolingException => Left(e.getMessage) }

  def request(requestId: String): Request = client.requestsGet(requestId)

  def output(requestId: String, from: Long): OutputPage =
    client.requestsOutput(requestId, Some(from))
}

object DederServer {

  /** A readable line for an output entry, e.g. `[INFO] [app] Compiling 3 files`, if it is shown at `logLevel`. */
  def formatEntry(entry: OutputEntry, logLevel: LogLevel): Option[String] = entry match {
    case e: Output => Some(e.text)
    case e: Log =>
      val module = moduleLabel(e.moduleId)
      Option.when(e.level.ordinal <= logLevel.ordinal)(s"[${e.level}] $module${e.message}")
    case e: CompileDiagnostic =>
      val module = moduleLabel(Some(e.moduleId))
      val location = Seq(e.path, e.line.map(_.toString), e.column.map(_.toString)).flatten.mkString(":")
      Some(s"[${e.severity}] $module$location ${e.message}")
    case _ => None
  }

  /** The process the task wants the client to run, if the entry is one. */
  def runSubprocess(entry: OutputEntry): Option[RunSubprocess] = entry match {
    case e: RunSubprocess => Some(e)
    case _                => None
  }

  private def moduleLabel(moduleId: Option[String]): String =
    moduleId.map(m => s"[$m] ").getOrElse("")
}
