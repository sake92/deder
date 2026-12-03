package ba.sake.deder.cli

import java.io.{ByteArrayOutputStream, IOException, OutputStream}
import java.nio.channels.*
import java.util.concurrent.BlockingQueue
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.writeJson
import ba.sake.deder.DederProjectState

class CliClientSocketWriter(
    projectState: DederProjectState,
    clientChannel: SocketChannel,
    clientId: String,
    serverMessages: BlockingQueue[CliServerMessage]
) extends Runnable, StrictLogging {

  private val MaxMessageChunkSize = 30_000

  // Reused across messages (only this thread writes), so each message is one write to the socket.
  private val lineBuffer = new ByteArrayOutputStream(8 * 1024)

  /** Writes one NDJSON line. Default `writeJson` output is compact, i.e. it has ZERO SPACES/NEWLINES!!! */
  private def writeLine(message: CliServerMessage, outputStream: OutputStream): Unit =
    lineBuffer.reset()
    message.writeJson(lineBuffer)
    lineBuffer.write('\n')
    lineBuffer.writeTo(outputStream)

  /** Write a large-text message split into chunks to keep each JSON line under avaje-jsonb's
    * hardcoded 50 K string-buffer limit.
    */
  private def writeChunks(
      text: String,
      makeMsg: String => CliServerMessage,
      outputStream: OutputStream
  ): Unit =
    text.grouped(MaxMessageChunkSize).foreach(chunk => writeLine(makeMsg(chunk), outputStream))

  override def run(): Unit = {
    try {
      val outputStream = Channels.newOutputStream(clientChannel)
      var running = true
      while running do {
        // newline delimited JSON messages
        val message = serverMessages.take()
        message match
          case CliServerMessage.Output(text) if text.length > MaxMessageChunkSize =>
            writeChunks(text, CliServerMessage.Output(_), outputStream)
          case CliServerMessage.Log(text, level) if text.length > MaxMessageChunkSize =>
            writeChunks(text, CliServerMessage.Log(_, level), outputStream)
          case _ =>
            writeLine(message, outputStream)
        running = !message.isInstanceOf[CliServerMessage.Exit] // to exit this thread..
      }
    } catch {
      case e: IOException => // all good, client disconnected..
    } finally {
      logger.info(s"Client ${clientId} disconnected... Bye!")
      if clientChannel.isOpen then clientChannel.close()
      projectState.removeWatchedTasks(clientId)
    }
  }
}
