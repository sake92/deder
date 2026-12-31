package ba.sake.deder.testing.forked

import ba.sake.tupson.{*, given}
import ba.sake.deder.testing.*

object ForkedTestMain {
  // Stream the payload straight to the file: it can be large (all suites with their reports).
  private def writeResults(resultsFile: String, payload: ForkedTestResultsPayload): Unit = {
    val path = os.Path(resultsFile)
    os.makeDir.all(path / os.up)
    val out = java.nio.file.Files.newOutputStream(path.toNIO)
    try payload.writeJson(out)
    finally out.close()
  }

  private val JupiterFrameworkClassName = "com.github.sbt.junit.jupiter.api.JupiterFramework"

  // JUnitPlatformRunner needs JUnit's classes, which only projects with JUnit 5+ tests have, so don't touch it otherwise
  private def frameworkRunners(
      args: ForkedTestArgs,
      classLoader: ClassLoader,
      logger: ForkedTestLogger,
      hooks: ForkRunnerHooks
  ): Map[String, FrameworkRunner] =
    if args.discoveredTests.exists(_.frameworkClassName == JupiterFrameworkClassName) then
      Map(JupiterFrameworkClassName -> new JUnitPlatformRunner(args.testParallelism, classLoader, logger, hooks))
    else Map.empty

  /** A killed server can't stop its test JVMs, and a test that hangs would then run forever. */
  private def exitWithServer(): Unit =
    // halt, because shutdown hooks of the tests can hang too
    ProcessHandle.current().parent().ifPresent(server => server.onExit().thenRun(() => Runtime.getRuntime.halt(1)))

  def main(args: Array[String]): Unit = {
    if (args.length < 1) {
      System.err.println("Usage: ForkedTestMain <args-file-path>")
      System.exit(2)
    }
    exitWithServer()
    val argsFilePath = args(0)
    val forkedArgs = os.read.bytes(os.Path(argsFilePath)).parseJson[ForkedTestArgs]

    // Install capturing stdout BEFORE any logger captures System.out so logger writes flow through
    // the per-suite capture path.
    val (reporter, capture) = ForkedTestReporter.install(forkedArgs.flushIntervalMs)
    reporter.emit(ForkedTestEnvelope.ForkStarted(forkedArgs.forkId))

    // forked JVM already has the full classpath on -cp; use the system classloader directly.
    val classLoader = ClassLoader.getSystemClassLoader

    val logger = new ForkedTestLogger

    try {
      val cancelFilePath = os.Path(forkedArgs.cancelFile)
      val hooks = ForkRunnerHooks(capture, reporter)
      val testRunner = new DederTestRunner(
        testParallelism = forkedArgs.testParallelism,
        discoveredTests = forkedArgs.discoveredTests,
        frameworkOverrides = Map.empty,
        classLoader = classLoader,
        logger = logger,
        forkHooks = Some(hooks),
        isCancelled = () => forkedArgs.cancelFile.nonEmpty && os.exists(cancelFilePath),
        frameworkRunners = frameworkRunners(forkedArgs, classLoader, logger, hooks)
      )
      val results = testRunner.run(
        DederTestOptions(
          testSelectors = forkedArgs.testSelectors,
          frameworkArgs = forkedArgs.frameworkArgs
        )
      )
      val payload = ForkedTestResultsPayload(results, testRunner.perClassStats)
      writeResults(forkedArgs.resultsFile, payload)
      reporter.emit(ForkedTestEnvelope.ForkCompleted(forkedArgs.forkId, results.total, results.passed, results.failed))
      System.exit(if results.success then 0 else 1)
    } catch {
      case e: Throwable =>
        // On any crash during initialization or execution (e.g. NoSuchMethodError
        // from a framework with a mismatched Scala version), write an error payload
        // so the orchestrator doesn't keep retrying forever.
        val errorMessage = s"The forked test runner failed, so the results of its suites are lost: $e"
        System.err.println(errorMessage)
        val errorResults = DederTestResults(
          total = forkedArgs.discoveredTests.flatMap(_.testClasses).size,
          passed = 0,
          failed = 0,
          errors = forkedArgs.discoveredTests.flatMap(_.testClasses).size,
          skipped = 0,
          duration = 0L,
          failedTestNames =
            forkedArgs.discoveredTests.flatMap(_.testClasses.map(tc => s"${tc.className}.${tc.className}")),
          suites = forkedArgs.discoveredTests.flatMap(_.testClasses).map { tc =>
            DederTestSuiteReport(
              name = tc.className,
              testCases = Seq(
                DederTestCaseReport(
                  name = tc.className,
                  classname = tc.className,
                  status = DederTestStatus.Error,
                  duration = 0L,
                  failure = Some(
                    DederTestFailure(
                      message = Some(errorMessage),
                      stackTrace = None
                    )
                  )
                )
              ),
              duration = 0L
            )
          }
        )
        try {
          val payload = ForkedTestResultsPayload(errorResults, Map.empty)
          writeResults(forkedArgs.resultsFile, payload)
        } catch {
          case _: Throwable => // best effort
        }
        System.exit(1)
    }
  }
}
