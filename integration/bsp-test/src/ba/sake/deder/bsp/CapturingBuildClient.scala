package ba.sake.deder.bsp


import java.util.concurrent.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.*

class CapturingBuildClient extends BuildClient {
  val taskStarts = new ConcurrentLinkedQueue[TaskStartParams]()
  val taskFinishes = new ConcurrentLinkedQueue[TaskFinishParams]()
  val diagnostics = new ConcurrentLinkedQueue[PublishDiagnosticsParams]()
  val taskProgresses = new ConcurrentLinkedQueue[TaskProgressParams]()
  val runOutput = new ConcurrentLinkedQueue[PrintParams]()
  val messages = new ConcurrentLinkedQueue[ShowMessageParams]()
  val didChangeNotifications = new ConcurrentLinkedQueue[DidChangeBuildTarget]()

  def clear(): Unit =
    taskStarts.clear()
    taskFinishes.clear()
    diagnostics.clear()
    taskProgresses.clear()
    didChangeNotifications.clear()
    runOutput.clear()
    messages.clear()

  def awaitTaskStart(
      timeout: FiniteDuration = 15.seconds,
      predicate: TaskStartParams => Boolean = _ => true
  ): Option[TaskStartParams] =
    pollUntil(timeout)(taskStarts.asScala.find(predicate))

  def awaitTaskStarts(count: Int, timeout: FiniteDuration = 15.seconds): Seq[TaskStartParams] =
    val buffer = Seq.newBuilder[TaskStartParams]
    val deadline = System.currentTimeMillis() + timeout.toMillis
    while buffer.knownSize < count && System.currentTimeMillis() < deadline do
      val item = taskStarts.poll()
      if item != null then buffer += item
      else Thread.sleep(50)
    buffer.result()

  def awaitTaskFinish(
      timeout: FiniteDuration = 15.seconds,
      predicate: TaskFinishParams => Boolean = _ => true
  ): Option[TaskFinishParams] =
    pollUntil(timeout)(taskFinishes.asScala.find(predicate))

  def awaitTaskFinishes(count: Int, timeout: FiniteDuration = 15.seconds): Seq[TaskFinishParams] =
    val buffer = Seq.newBuilder[TaskFinishParams]
    val deadline = System.currentTimeMillis() + timeout.toMillis
    while buffer.knownSize < count && System.currentTimeMillis() < deadline do
      val item = taskFinishes.poll()
      if item != null then buffer += item
      else Thread.sleep(50)
    buffer.result()

  def awaitDiagnostic(
      timeout: FiniteDuration = 15.seconds,
      predicate: PublishDiagnosticsParams => Boolean = _ => true
  ): Option[PublishDiagnosticsParams] =
    pollUntil(timeout)(diagnostics.asScala.find(predicate))

  def awaitTaskProgress(
      timeout: FiniteDuration = 15.seconds,
      predicate: TaskProgressParams => Boolean = _ => true
  ): Option[TaskProgressParams] =
    pollUntil(timeout)(taskProgresses.asScala.find(predicate))

  def awaitTargetDidChange(
      timeout: FiniteDuration = 15.seconds,
      predicate: DidChangeBuildTarget => Boolean = _ => true
  ): Option[DidChangeBuildTarget] =
    pollUntil(timeout)(didChangeNotifications.asScala.find(predicate))

  def awaitRunOutput(text: String, timeout: FiniteDuration = 60.seconds): Option[PrintParams] =
    pollUntil(timeout)(runOutput.asScala.find(_.getMessage.contains(text)))

  private def pollUntil[T](timeout: FiniteDuration)(check: => Option[T]): Option[T] =
    val deadline = System.currentTimeMillis() + timeout.toMillis
    while System.currentTimeMillis() < deadline do
      check match
        case s @ Some(_) => return s
        case None        => Thread.sleep(50)
    None

  override def onBuildTaskStart(p: TaskStartParams): Unit = taskStarts.add(p)
  override def onBuildTaskFinish(p: TaskFinishParams): Unit = taskFinishes.add(p)
  override def onBuildPublishDiagnostics(p: PublishDiagnosticsParams): Unit = diagnostics.add(p)
  override def onBuildTaskProgress(p: TaskProgressParams): Unit = taskProgresses.add(p)
  override def onBuildTargetDidChange(p: DidChangeBuildTarget): Unit = didChangeNotifications.add(p)
  override def onBuildShowMessage(p: ShowMessageParams): Unit = messages.add(p)
  override def onBuildLogMessage(p: LogMessageParams): Unit = ()
  override def onRunPrintStdout(p: PrintParams): Unit = runOutput.add(p)
  override def onRunPrintStderr(p: PrintParams): Unit = runOutput.add(p)
}

