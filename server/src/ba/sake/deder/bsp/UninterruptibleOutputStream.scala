package ba.sake.deder.bsp

import java.io.{IOException, OutputStream}
import java.util.concurrent.{ExecutionException, Executors, RejectedExecutionException}

/** Writes from its own thread, which nobody interrupts. Interrupting a thread that writes to a socket channel closes the
  * channel, and task threads, which send notifications to the client, are interrupted when a cancelled task doesn't stop
  * in time. The whole BSP session would end.
  *
  * The interrupt is not lost: the calling thread has its flag set after the write.
  */
private[bsp] class UninterruptibleOutputStream(out: OutputStream) extends OutputStream {

  private val writer = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("bsp-writer").factory())

  override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

  override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
    onWriter(() => out.write(bytes, offset, length))

  override def flush(): Unit = onWriter(() => out.flush())

  override def close(): Unit = {
    writer.shutdown()
    out.close()
  }

  private def onWriter(action: Runnable): Unit = {
    val done =
      try writer.submit(action)
      catch case e: RejectedExecutionException => throw IOException("The BSP connection is closed", e)
    var interrupted = false
    try {
      var waiting = true
      while waiting do
        try {
          done.get()
          waiting = false
        } catch {
          case _: InterruptedException => interrupted = true
          case e: ExecutionException   => throw e.getCause
        }
    } finally if interrupted then Thread.currentThread().interrupt()
  }
}
