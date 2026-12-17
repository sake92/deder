package ba.sake.deder.tooling

import java.nio.file.Paths
import java.util.UUID
import scala.compiletime.uninitialized
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.Json
import ba.sake.ekser.{Peer, RpcContext, RpcError, RpcException, RpcHandler, RunningServer, UnixSocket}
import ba.sake.deder.{CloseUtils, DederGlobals, ProjectContext}

/** Serves the Deder Tooling Protocol on `.deder/server-tooling.sock`: JSON-RPC 2.0, one message per line, with Ekser.
  * See docs/content/reference/tooling-protocol.md.
  */
class ToolingServer(handlers: ToolingHandlers) extends StrictLogging {

  private var server: RunningServer = uninitialized

  /** Starts listening and returns. Ekser's accept thread keeps the server alive until [[stop]]. */
  def start(): Unit = {
    val relativeSocketPath = ToolingServer.SocketPath
    os.makeDir.all(DederGlobals.projectRootDir / os.RelPath(relativeSocketPath) / os.up)
    // Ekser runs every call on its own thread: give each one the project context of the server
    val handler = ToolingServer.handler(handlers.handle, ProjectContext.requireCurrent)
    // unix limitation for socket path is 108 bytes, so use relative path
    server = UnixSocket.serve(Paths.get(relativeSocketPath)) { conn =>
      val connectionId = UUID.randomUUID().toString.take(8)
      logger.debug(s"Tooling client $connectionId connected")
      Peer(conn, handler, name = s"tooling-$connectionId")
    }
    logger.info(s"Tooling server listening on $relativeSocketPath")
  }

  def stop(): Unit =
    CloseUtils.quietly { if server != null then server.close() }
}

object ToolingServer {
  val SocketPath = ".deder/server-tooling.sock"

  /** Decodes each call and runs `handle` on it, in `context`. */
  private[tooling] def handler(handle: ToolingCall => Either[RpcError, Json], context: ProjectContext): RpcHandler =
    (ctx: RpcContext) => {
      val call = JsonRpc.decodeCall(ctx.method, ctx.params)
      ProjectContext.run(context)(handle(call)).fold(e => throw RpcException(e), identity)
    }
}
