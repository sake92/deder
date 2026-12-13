package ba.sake.deder.tooling

import java.io.{BufferedReader, InputStreamReader, OutputStream}
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{AsynchronousCloseException, Channels, ServerSocketChannel, SocketChannel}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.util.UUID
import scala.compiletime.uninitialized
import scala.util.Using
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.Json
import ba.sake.deder.{CloseUtils, DederGlobals, ProjectContext}

/** Serves the Deder Tooling Protocol on `.deder/server-tooling.sock`: JSON-RPC 2.0, one message per line. See
  * docs/content/reference/tooling-protocol.md.
  */
class ToolingServer(handlers: ToolingHandlers) extends StrictLogging {

  private var serverChannel: ServerSocketChannel = uninitialized

  def start(): Unit = {
    val relativeSocketPath = ToolingServer.SocketPath
    val socketPath = DederGlobals.projectRootDir / os.RelPath(relativeSocketPath)
    os.makeDir.all(socketPath / os.up)
    Files.deleteIfExists(socketPath.toNIO)

    // unix limitation for socket path is 108 bytes, so use relative path
    val address = UnixDomainSocketAddress.of(Paths.get(relativeSocketPath))
    serverChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
    serverChannel.bind(address)
    logger.info(s"Tooling server listening on $relativeSocketPath")

    try {
      while true do {
        val channel = serverChannel.accept()
        val connectionId = UUID.randomUUID().toString.take(8)
        Thread
          .ofVirtual()
          .name(s"tooling-connection-$connectionId")
          .start(ProjectContext.runnable { serve(channel, connectionId) })
      }
    } catch {
      case _: AsynchronousCloseException if !serverChannel.isOpen => // stop() during shutdown
    } finally stop()
  }

  private def serve(channel: SocketChannel, connectionId: String): Unit = {
    logger.debug(s"Tooling client $connectionId connected")
    Using.resource(channel) { _ =>
      val reader = new BufferedReader(new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
      val out = Channels.newOutputStream(channel)
      def send(line: String): Unit = out.synchronized {
        try {
          out.write((line + "\n").getBytes(StandardCharsets.UTF_8))
          out.flush()
        } catch { case NonFatal(e) => logger.debug(s"Tooling client $connectionId: write failed: ${e.getMessage}") }
      }
      val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet[Thread]()
      try {
        var line = reader.readLine()
        while line != null do {
          if line.trim.nonEmpty then {
            val request = line
            // one thread per request: a slow request must not block others on the same connection
            val thread = Thread.ofVirtual().unstarted(ProjectContext.runnable {
              try respond(request, send)
              finally inFlight.remove(Thread.currentThread())
            })
            inFlight.add(thread)
            thread.start()
          }
          line = reader.readLine()
        }
      } catch {
        case NonFatal(e) => logger.debug(s"Tooling client $connectionId: read failed: ${e.getMessage}")
      }
      // the client may close its sending side right after the last request (e.g. `nc`, `deder api` with piped
      // input): answer what is in flight before closing the connection
      inFlight.forEach(t => CloseUtils.quietly(t.join()))
    }
    logger.debug(s"Tooling client $connectionId disconnected")
  }

  private[tooling] def respond(line: String, send: String => Unit): Unit =
    JsonRpc.parseRequest(line) match {
      case Left((id, error)) => send(JsonRpc.errorLine(id, error))
      case Right(request) =>
        val response = handlers.handle(request.method, request.params)
        // a request without id is a notification: it gets no response
        request.id.foreach { id =>
          response match {
            case Right(resultJson) => send(JsonRpc.resultLine(id, resultJson))
            case Left(error)       => send(JsonRpc.errorLine(Some(id), error))
          }
        }
    }

  def stop(): Unit =
    CloseUtils.quietly { if serverChannel != null && serverChannel.isOpen then serverChannel.close() }
}

object ToolingServer {
  val SocketPath = ".deder/server-tooling.sock"
}
