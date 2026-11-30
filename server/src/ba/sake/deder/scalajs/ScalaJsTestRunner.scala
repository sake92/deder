package ba.sake.deder.scalajs

import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.scalajs.workerapi.{JsModuleKind, ScalaJsWorker}
import ba.sake.deder.{DederGlobals, RequestContext, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.config.DederProject.ScalaJsModuleKind
import ba.sake.deder.testing.*

class ScalaJsTestRunner(
    worker: ScalaJsWorker,
    notifications: ServerNotificationsLogger,
    moduleId: String
) extends StrictLogging {

  def run(
      discoveredTests: Seq[DiscoveredFrameworkTests],
      linkedJsDir: os.Path,
      moduleKind: ScalaJsModuleKind,
      testOptions: DederTestOptions,
      testParallelism: Int
  ): DederTestResults = {
    ensureNodeAvailable()

    val adapter = worker.testAdapter(
      (linkedJsDir / "main.js").toNIO,
      JsModuleKind.valueOf(moduleKind.name()),
      new DederScalaJsLogger(notifications, moduleId)
    )
    try {
      val testFrameworkNames = discoveredTests.map(_.frameworkClassName).distinct
      val loadedFrameworks = testFrameworkNames
        .zip(adapter.loadFrameworks(testFrameworkNames.map(n => java.util.List.of(n)).asJava).asScala)
        .collect { case (name, f) if f != null => name -> f }
        .toMap

      if loadedFrameworks.isEmpty then
        notifications.add(
          ServerNotification.logWarning(
            s"No test frameworks found for Scala.js module '$moduleId'. Tried: ${testFrameworkNames.mkString(", ")}",
            Some(moduleId),
            source = Some("scalajs")
          )
        )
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

  private def ensureNodeAvailable(): Unit = {
    try {
      val res = os.proc("node", "--version").call(check = false, timeout = 10000)
      if res.exitCode != 0 then
        throw RuntimeException(
          "Node.js is required for running Scala.js tests but 'node' returned a non-zero exit code. " +
            "Please install Node.js and ensure 'node' is on your PATH."
        )
    } catch {
      case _: java.io.IOException =>
        throw RuntimeException(
          "Node.js is required for running Scala.js tests but 'node' was not found on PATH. " +
            "Please install Node.js: https://nodejs.org/"
        )
    }
  }
}
