package ba.sake.deder.cli

import java.io.{ByteArrayOutputStream, IOException, OutputStream}
import java.nio.channels.*
import java.util.concurrent.BlockingQueue
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.writeJson
import ba.sake.deder.project.DederProjectState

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
    * hardcoded 50 K string-buffer limit. All chunks except the last are marked `partial`,
    * so the client prints them without a trailing newline and the text is reassembled exactly.
    */
  private def writeChunks(
      text: String,
      makeMsg: (String, Boolean) => CliServerMessage,
      outputStream: OutputStream
  ): Unit =
    CliClientSocketWriter.splitChunks(text, MaxMessageChunkSize).foreach { case (chunk, isLast) =>
      writeLine(makeMsg(chunk, !isLast), outputStream)
    }

  override def run(): Unit = {
    try {
      val outputStream = Channels.newOutputStream(clientChannel)
      var running = true
      while running do {
        // newline delimited JSON messages
        val message = serverMessages.take()
        message match
          case CliServerMessage.Output(text, false) if text.length > MaxMessageChunkSize =>
            writeChunks(text, CliServerMessage.Output(_, _), outputStream)
          case CliServerMessage.Log(text, level, false) if text.length > MaxMessageChunkSize =>
            writeChunks(text, CliServerMessage.Log(_, level, _), outputStream)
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

object CliClientSocketWriter {

  /** Splits `text` into chunks of at most `maxSize` chars, never between a surrogate pair.
    * Returns each chunk with a flag telling whether it is the last one.
    */
  private[cli] def splitChunks(text: String, maxSize: Int): Seq[(String, Boolean)] = {
    require(maxSize >= 2, "maxSize must be at least 2")
    val chunks = Seq.newBuilder[(String, Boolean)]
    var start = 0
    while start < text.length do {
      var end = math.min(start + maxSize, text.length)
      if end < text.length && Character.isHighSurrogate(text.charAt(end - 1)) then end -= 1
      chunks += (text.substring(start, end) -> (end == text.length))
      start = end
    }
    chunks.result()
  }
}
