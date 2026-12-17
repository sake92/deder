package ba.sake.deder.tooling.client

import java.nio.file.Path
import scala.util.Using
import scala.util.control.NonFatal
import ba.sake.tupson.{*, given}
import ba.sake.ekser.{Peer, RpcException, RpcParams, RpcResult, UnixSocket}
import ba.sake.deder.tooling.protocol.models.*

/** Client of the Deder Tooling Protocol: JSON-RPC 2.0 over the server's `.deder/server-tooling.sock`, see
  * https://sake92.github.io/deder/reference/tooling-protocol.html
  *
  * One method per protocol method, pairing its params and result types. The models are generated from the protocol's
  * JSON Schemas, see `scripts/gen-tooling-models.sh`. JSON-RPC itself is Ekser's (https://github.com/sake92/ekser).
  */
final class DederToolingClient(socketPath: Path) {
  import DederToolingClient.*

  def serverInfo(): ServerInfo = call[NoParams, ServerInfo]("server/info", NoParams())
  def modules(): Seq[Module] = call[NoParams, Seq[Module]]("modules/list", NoParams())
  def tasks(params: TasksListParams = TasksListParams()): Seq[Task] =
    call[TasksListParams, Seq[Task]]("tasks/list", params)
  def plan(params: TasksPlanParams): Plan = call[TasksPlanParams, Plan]("tasks/plan", params)
  def runTask(params: TasksRunParams): RunResult = call[TasksRunParams, RunResult]("tasks/run", params)
  def requests(): Seq[Request] = call[NoParams, Seq[Request]]("requests/list", NoParams())
  def request(requestId: String): Request = call[RequestIdParams, Request]("requests/get", RequestIdParams(requestId))
  def history(params: RequestsHistoryParams = RequestsHistoryParams()): Seq[Request] =
    call[RequestsHistoryParams, Seq[Request]]("requests/history", params)
  def output(requestId: String, from: Long): OutputPage =
    call[RequestsOutputParams, OutputPage]("requests/output", RequestsOutputParams(requestId, Some(from)))
  def cancel(requestId: String): CancelResult =
    call[RequestIdParams, CancelResult]("requests/cancel", RequestIdParams(requestId))
  def taskStats(): Seq[TaskStats] = call[NoParams, Seq[TaskStats]]("stats/tasks", NoParams())
  def caches(): Seq[Cache] = call[NoParams, Seq[Cache]]("caches/list", NoParams())
  def purgeCaches(): PurgeResult = call[NoParams, PurgeResult]("caches/purge", NoParams())
  def plugins(): Seq[Plugin] = call[NoParams, Seq[Plugin]]("plugins/list", NoParams())

  /** Runs `onExit` once, on another thread, when the Deder server process exits: `deder shutdown`, inactivity, a crash.
    * Tools started with `deder tool` use it so they do not outlive the server they show. Watches the server's `pid`
    * from `server/info`, so the server must be running when this is called.
    */
  def onServerExit(onExit: () => Unit): Unit =
    watchProcess(serverInfo().pid, onExit)

  /** One connection per call: cheap on a Unix socket, and nothing to reconnect when the server restarts. */
  private def call[P: JsonRW, R: JsonRW](method: String, params: P): R = {
    val result =
      try Using.resource(Peer(UnixSocket.connect(socketPath), name = "deder-tooling-client")) { peer =>
          peer.request(method, RpcParams.encode(params))
        }
      catch {
        // also the server closing the connection without a response: -32603 "Internal error: connection closed"
        case e: RpcException => throw DederToolingException(e.error.code, s"$method: ${e.error.message}")
        case NonFatal(e) => throw DederToolingException(0, s"$method: cannot reach the Deder server: ${e.getMessage}")
      }
    try RpcResult.decode[R](result)
    catch { case e: RpcException => throw DederToolingException(0, s"$method: ${e.error.message}") }
  }
}

object DederToolingClient {

  /** The socket of the Deder server running in `projectRoot`. */
  def forProject(projectRoot: Path): DederToolingClient =
    DederToolingClient(projectRoot.resolve(".deder").resolve("server-tooling.sock"))

  /** Runs `onExit` on another thread once process `pid` exits, right away if it is already gone. */
  private[tooling] def watchProcess(pid: Long, onExit: () => Unit): Unit = {
    val handle = ProcessHandle.of(pid)
    if handle.isPresent then handle.get.onExit().thenRun(() => onExit())
    else Thread.ofPlatform().name("deder-server-exit").start(() => onExit())
  }

  private case class NoParams() derives JsonRW
}

/** A JSON-RPC error (`code` as in the protocol reference; -32603 also when the connection closed early), or a server
  * that can't be reached or a result that can't be decoded (`code` 0).
  */
final class DederToolingException(val code: Int, message: String) extends RuntimeException(message)
