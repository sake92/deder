package ba.sake.deder.tooling.client

import java.io.{BufferedReader, InputStreamReader}
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{Channels, SocketChannel}
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import scala.util.Using
import ba.sake.tupson.{*, given}
import ba.sake.deder.tooling.protocol.models.*

/** Client of the Deder Tooling Protocol: JSON-RPC 2.0 over the server's `.deder/server-tooling.sock`, see
  * https://sake92.github.io/deder/reference/tooling-protocol.html
  *
  * One method per protocol method, pairing its params and result types. The models are generated from the protocol's
  * JSON Schemas, see `scripts/gen-tooling-models.sh`.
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

  private val ids = AtomicLong()

  /** One connection per call: cheap on a Unix socket, and no connection state to manage. */
  private def call[P: JsonRW, R: JsonRW](method: String, params: P): R = {
    val request = RpcRequest("2.0", ids.incrementAndGet(), method, params)
    val line = Using.resource(SocketChannel.open(StandardProtocolFamily.UNIX)) { channel =>
      channel.connect(UnixDomainSocketAddress.of(socketPath))
      val out = Channels.newOutputStream(channel)
      out.write((request.toJson() + "\n").getBytes(StandardCharsets.UTF_8))
      out.flush()
      channel.shutdownOutput()
      val reader = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
      Option(reader.readLine()).getOrElse(throw DederToolingException(0, s"$method: no response from the Deder server"))
    }
    val response = line.parseJson[RpcResponse[R]]
    (response.result, response.error) match {
      case (_, Some(error))   => throw DederToolingException(error.code, s"$method: ${error.message}")
      case (Some(result), _)  => result
      case (None, None)       => throw DederToolingException(0, s"$method: response has neither result nor error")
    }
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
  private case class RpcRequest[P](jsonrpc: String, id: Long, method: String, params: P) derives JsonRW
  private case class RpcError(code: Int, message: String) derives JsonRW
  private case class RpcResponse[R](result: Option[R] = None, error: Option[RpcError] = None) derives JsonRW
}

/** A JSON-RPC error from the server (`code` as in the protocol reference), or a broken connection (`code` 0). */
final class DederToolingException(val code: Int, message: String) extends RuntimeException(message)
