package ba.sake.deder.tooling

import java.nio.file.Paths
import java.util.UUID
import scala.compiletime.uninitialized
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.ekser.{Peer, RpcContext, RpcError, RpcHandler, RpcRoutes, RunningServer, UnixSocket}
import ba.sake.deder.core.{CloseUtils, DederGlobals, ProjectContext}
import ba.sake.deder.tooling.generated.servers.ToolingServer

/** Serves the Deder Tooling Protocol on `.deder/server-tooling.sock`: JSON-RPC 2.0, one message per line, with Ekser.
  * The routes are [[ToolingServer]], generated from tooling-protocol/openrpc.json. See
  * docs/content/reference/tooling-protocol.md.
  */
class ToolingSocketServer(handlers: ToolingHandlers) extends StrictLogging {

  private var server: RunningServer = uninitialized

  /** Starts listening and returns. Ekser's accept thread keeps the server alive until [[stop]]. */
  def start(): Unit = {
    val relativeSocketPath = ToolingSocketServer.SocketPath
    os.makeDir.all(DederGlobals.projectRootDir / os.RelPath(relativeSocketPath) / os.up)
    // Ekser runs every call on its own thread: give each one the project context of the server
    val handler = ToolingSocketServer.handler(ToolingServer(handlers).routes, ProjectContext.requireCurrent)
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

object ToolingSocketServer extends StrictLogging {
  val SocketPath = ".deder/server-tooling.sock"

  /** Runs `routes` in `context`. A failure that is not an [[ba.sake.ekser.RpcException]] is logged and answered with
    * -32603 and its message.
    */
  private[tooling] def handler(routes: RpcRoutes, context: ProjectContext): RpcHandler = {
    val withErrors = RpcHandler.exceptions(RpcHandler(routes)) { case NonFatal(e) =>
      logger.warn("Tooling call failed", e)
      RpcError.internalError(Option(e.getMessage).getOrElse(e.toString))
    }
    (ctx: RpcContext) => ProjectContext.run(context)(withErrors.handle(ctx))
  }
}
