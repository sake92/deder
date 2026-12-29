package ba.sake.deder.scalanative

import ba.sake.deder.tasks.IsolatedWorkerLoader
import ba.sake.deder.scalanative.workerapi.ScalaNativeWorker

/** Scala Native `tools`/`test-runner` at the version a module needs, see [[IsolatedWorkerLoader]]. */
object ScalaNativeWorkerLoader
    extends IsolatedWorkerLoader[ScalaNativeWorker](
      toolName = "Scala Native",
      // Must match `versions.scalaNative` in Deder's own `deder.pkl` (the version the worker is compiled against).
      baselineVersion = "0.5.13",
      compatibleSegments = 2,
      implClassName = "ba.sake.deder.scalanative.worker.ScalaNativeWorkerImpl",
      sharedPrefixes = Seq("ba.sake.deder.scalanative.workerapi.", "sbt.testing."),
      toolDependencies = version =>
        Seq(
          s"org.scala-native:tools_3:$version",
          s"org.scala-native:test-runner_3:$version"
        ),
      // the linker must match the module's nativelib: e.g. the 0.5.13 linker references runtime symbols
      // (Thread$.scalanative_externalThread_adopt) that 0.5.10's nativelib lacks ("Unreachable symbols found")
      exactVersion = true
    )
