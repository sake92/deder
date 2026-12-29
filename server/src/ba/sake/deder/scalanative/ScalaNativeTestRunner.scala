package ba.sake.deder.scalanative

import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.scalanative.workerapi.ScalaNativeWorker
import ba.sake.deder.core.{DederGlobals, RequestContext, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.testing.*

class ScalaNativeTestRunner(
    worker: ScalaNativeWorker,
    notifications: ServerNotificationsLogger,
    moduleId: String
) extends StrictLogging {

  def run(
      discoveredTests: Seq[DiscoveredFrameworkTests],
      nativeBinaryPath: os.Path,
      testOptions: DederTestOptions,
      testParallelism: Int
  ): DederTestResults = {
    val adapter = worker.testAdapter(nativeBinaryPath.toNIO, new DederScalaNativeLogger(notifications, moduleId))
    try {
      val nativeFwNames = discoveredTests.map(_.frameworkClassName).distinct
      val loadedFrameworks = nativeFwNames
        .zip(adapter.loadFrameworks(nativeFwNames.map(n => java.util.List.of(n)).asJava).asScala)
        .collect { case (name, f) if f != null => name -> f }
        .toMap
      
      if loadedFrameworks.isEmpty then
        notifications.add(ServerNotification.logWarning(
          s"No test frameworks found for Scala Native module '$moduleId'. Tried: ${nativeFwNames.mkString(", ")}",
          Some(moduleId),
          source = Some("scalanative")
        ))
        return DederTestResults.empty

      val dederLogger = new DederTestLogger(notifications, moduleId) {
        override def showStackTraces: Boolean = false
      }

      val testRunner = DederTestRunner(testParallelism, discoveredTests, loadedFrameworks, getClass.getClassLoader, dederLogger, isCancelled = {
        () => {
          val requestId = RequestContext.current.get().requestId
          requestId != null && {
            val tok = DederGlobals.cancellationTokens.get(requestId)
            tok != null && tok.get()
          }
        }
      })
      testRunner.run(testOptions)
    } finally {
      adapter.close()
    }
  }
}
