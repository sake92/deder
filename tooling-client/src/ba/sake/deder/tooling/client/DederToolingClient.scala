package ba.sake.deder.tooling.client

import java.nio.file.Path
import scala.util.Using
import scala.util.control.NonFatal
import ba.sake.tupson.Json
import ba.sake.ekser.{Peer, RpcClient, RpcException, UnixSocket}
import ba.sake.deder.tooling.protocol.clients.ToolingClient

/** Client of the Deder Tooling Protocol: JSON-RPC 2.0 over the server's `.deder/server-tooling.sock`, see
  * https://sake92.github.io/deder/reference/tooling-protocol.html
  *
  * The methods are [[ToolingClient]]'s, generated from tooling-protocol/openrpc.json (see
  * `openapi4sGenerate` in `deder.pkl`). Each call opens its own connection: cheap on a Unix socket, and nothing to
  * reconnect when the server restarts. An error response or an unreachable server is a [[DederToolingException]]; a
  * result that doesn't fit its model is Ekser's `RpcException` (-32603).
  */
final class DederToolingClient(socketPath: Path) extends ToolingClient(DederToolingClient.PerCallRpcClient(socketPath)) {

  /** Runs `onExit` once, on another thread, when the Deder server process exits: `deder shutdown`, inactivity, a crash.
    * Tools started with `deder tool` use it so they do not outlive the server they show. Watches the server's `pid`
    * from `server/info`, so the server must be running when this is called.
    */
  def onServerExit(onExit: () => Unit): Unit =
    DederToolingClient.watchProcess(serverInfo().pid, onExit)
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

  /** Sends each call over a new connection, and turns its failures into [[DederToolingException]]s. */
  private final class PerCallRpcClient(socketPath: Path) extends RpcClient {

    override def request(method: String, params: Option[Json]): Json =
      withPeer(method)(_.request(method, params))

    override def notify(method: String, params: Option[Json]): Unit =
      withPeer(method)(_.notify(method, params))

    private def withPeer[T](method: String)(f: Peer => T): T =
      try Using.resource(Peer(UnixSocket.connect(socketPath), name = "deder-tooling-client"))(f)
      catch {
        // also the server closing the connection without a response: -32603 "Internal error: connection closed"
        case e: RpcException => throw DederToolingException(e.error.code, s"$method: ${e.error.message}")
        case NonFatal(e) => throw DederToolingException(0, s"$method: cannot reach the Deder server: ${e.getMessage}")
      }
  }
}

/** A JSON-RPC error (`code` as in the protocol reference; -32603 also when the connection closed early), or a server
  * that can't be reached (`code` 0).
  */
final class DederToolingException(val code: Int, message: String) extends RuntimeException(message)
