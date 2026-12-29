package ba.sake.deder.core

import java.util.concurrent.atomic.AtomicReference

/** Runs deeply recursive work (e.g. scalac/zinc compilation) on a platform thread with a large stack.
  *
  * Task code runs on virtual threads, whose maximum stack depth is bounded by the carrier thread's stack (the JVM
  * default `-Xss`, 1MB on Linux x64). Macro-heavy code such as derived JSON codecs of wide case classes makes the
  * Scala compiler recurse deeper than that, failing with `StackOverflowError`.
  *
  * Fork-locals ([[ProjectContext]], [[RequestContext]]), the OpenTelemetry context and the context classloader are
  * carried over to the new thread. If the calling thread is interrupted (request cancellation), the worker thread is
  * interrupted too, and the caller waits for it to finish before rethrowing, so no work outlives the task.
  */
object LargeStack {

  val DefaultStackSize: Long = 64L * 1024 * 1024

  def run[T](name: String, stackSize: Long = DefaultStackSize)(f: => T): T = {
    val projectContext = ProjectContext.current.get()
    val requestContext = RequestContext.current.get()
    val otelContext = io.opentelemetry.context.Context.current()
    val contextClassLoader = Thread.currentThread().getContextClassLoader

    val result = new AtomicReference[Either[Throwable, T]]()
    val body: Runnable = otelContext.wrap { () =>
      result.set(
        try
          Right(
            ProjectContext.current.unsupervisedWhere(projectContext) {
              RequestContext.current.unsupervisedWhere(requestContext)(f)
            }
          )
        catch case e: Throwable => Left(e)
      )
    }
    val thread = Thread.ofPlatform().name(name).daemon(true).stackSize(stackSize).unstarted(body)
    thread.setContextClassLoader(contextClassLoader)
    thread.start()

    try thread.join()
    catch {
      case e: InterruptedException =>
        thread.interrupt()
        // wait for the worker to stop, re-interrupting it until it does
        var stopped = false
        while !stopped do
          try {
            thread.join()
            stopped = true
          } catch { case _: InterruptedException => thread.interrupt() }
        throw e
    }

    result.get() match
      case Right(value) => value
      case Left(error)  => throw error
  }
}
