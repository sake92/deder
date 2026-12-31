package ba.sake.deder.testing

import scala.jdk.CollectionConverters.*
import ba.sake.deder.OutputCaptureContext
import ba.sake.deder.core.{DederGlobals, DederPath, RequestContext, ServerNotificationsLogger}
import ba.sake.deder.config.DederProject.{DederModule, JavaModule, JavaTestModule, ScalaTestModule, TestWorkingDir}
import ba.sake.deder.testing.forked.ForkedTestOrchestrator

/** Runs a test module's tests in forked JVMs. Shared by the `test` task and by plugins (`TaskContext.runTests`), which
  * may pass a different runtime classpath, e.g. one with instrumented classes.
  */
object ForkedTests {

  /** The directory the module's test JVMs start in, see `testWorkingDir` in DederProject.pkl. */
  def workingDir(module: DederModule): os.Path = {
    val moduleRoot = DederPath(module.root).absPath
    val isInProjectRoot = module match {
      case m: JavaModule => m.testWorkingDir == TestWorkingDir.PROJECT
      case _             => false
    }
    // the root doesn't have to exist, e.g. when all sources are generated or in other directories
    if !isInProjectRoot && os.isDir(moduleRoot) then moduleRoot else DederGlobals.projectRootDir
  }

  def run(
      module: DederModule,
      discoveredTests: Seq[DiscoveredFrameworkTests],
      runClasspath: Seq[os.Path],
      jvmOptions: Seq[String],
      javaHome: Option[os.Path],
      args: Seq[String],
      notifications: ServerNotificationsLogger,
      outDir: os.Path
  ): DederTestResults =
    OutputCaptureContext.withCapture(notifications, module.id) {
      val cpus = Runtime.getRuntime.availableProcessors()
      def resolve(n: Int): Int = if n == 0 then cpus else n
      val (forkEnv, testParallelism, maxTestForks) = module match {
        case m: JavaTestModule =>
          (m.forkEnv.asScala.to(Map), resolve(m.testParallelism.toInt), resolve(m.maxTestForks.toInt))
        case m: ScalaTestModule =>
          (m.forkEnv.asScala.to(Map), resolve(m.testParallelism.toInt), resolve(m.maxTestForks.toInt))
        case _ => (Map.empty, cpus, cpus)
      }
      val clientEnv = RequestContext.current.get().envVars
      val mergedEnv = clientEnv ++ forkEnv // forkEnv wins on conflict
      val results = FailedTests.run(args, outDir, notifications, module.id) { testOptions =>
        val forkedRun = ForkedTestOrchestrator.run(
          discoveredTests = discoveredTests,
          runtimeClasspath = runClasspath,
          workingDir = workingDir(module),
          jvmOptions = jvmOptions,
          envVars = mergedEnv,
          javaHome = javaHome.map(_.toString),
          testOptions = testOptions,
          notifications = notifications,
          moduleId = module.id,
          outDir = outDir,
          testParallelism = testParallelism,
          maxTestForks = maxTestForks,
          flushIntervalMs = DederGlobals.forkTestFlushIntervalMs
        )
        JUnitXmlReportWriter
          .outputDir(module, forkedRun.runDir)
          .foreach(JUnitXmlReportWriter.writeReports(forkedRun.results, _))
        forkedRun.results
      }
      NoTestsFound.mark(results, discoveredTests, args, DederGlobals.classesDir(module.id))
    }
}
