package ba.sake.deder.bsp

import java.util.concurrent.{CompletableFuture, ConcurrentLinkedQueue}
import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.{CompileParams, CompileResult}

/** A compile, test or run request that has not finished. */
private[bsp] class ActiveRequest(val originId: String) {
  @volatile var cancelled = false
  def cancel(): Unit = cancelled = true
}

/** A run request, with the process of the app. */
private[bsp] class RunningApp(originId: String) extends ActiveRequest(originId) {
  @volatile private var process: Option[os.SubProcess] = None

  def start(spawn: => os.SubProcess): Option[os.SubProcess] = synchronized {
    if !cancelled then process = Some(spawn)
    process
  }

  override def cancel(): Unit = synchronized {
    cancelled = true
    process.foreach { p =>
      p.wrapped.descendants().forEach(d => { d.destroy(); () })
      p.wrapped.destroy()
    }
  }
}

/** A running compilation, and the requests that wait for its result instead of compiling the same modules again. */
private[bsp] case class InFlightCompilation(
    modulesBeingCompiled: Set[String],
    primaryOriginId: String,
    compileFuture: CompletableFuture[CompileResult],
    pendingRequests: ConcurrentLinkedQueue[PendingRequest]
) {
  private var finished = false

  /** False if the compilation has just finished: nobody would answer the request any more. */
  def addPending(request: PendingRequest): Boolean = synchronized {
    if !finished then pendingRequests.add(request)
    !finished
  }

  def finish(): Seq[PendingRequest] = synchronized {
    finished = true
    val pending = pendingRequests.asScala.toSeq
    pendingRequests.clear()
    pending
  }
}

private[bsp] case class PendingRequest(
    params: CompileParams,
    resultFuture: CompletableFuture[CompileResult]
) {
  def originId: String = params.getOriginId
}
