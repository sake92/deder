package ba.sake.deder.scalajs

import ba.sake.deder.tasks.IsolatedWorkerLoader
import ba.sake.deder.scalajs.workerapi.ScalaJsWorker

/** Scala.js linker/test adapter at the version a module needs, see [[IsolatedWorkerLoader]]. */
object ScalaJsWorkerLoader
    extends IsolatedWorkerLoader[ScalaJsWorker](
      toolName = "Scala.js",
      // Must match `versions.scalaJs` in Deder's own `deder.pkl` (the version the worker is compiled against).
      baselineVersion = "1.22.0",
      compatibleSegments = 1,
      implClassName = "ba.sake.deder.scalajs.worker.ScalaJsWorkerImpl",
      sharedPrefixes = Seq("ba.sake.deder.scalajs.workerapi.", "sbt.testing."),
      toolDependencies = version =>
        Seq(
          s"org.scala-js:scalajs-linker_2.13:$version",
          s"org.scala-js:scalajs-sbt-test-adapter_2.13:$version",
          // Versioned independently of Scala.js; must match `versions.scalaJsNodejs` in Deder's own `deder.pkl`.
          "org.scala-js:scalajs-env-nodejs_2.13:1.6.0"
        )
    )
