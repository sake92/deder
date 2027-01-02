package ba.sake.deder.testing

// peek at https://github.com/scala-js/scala-js/blob/main/test-bridge/src/main/scala/org/scalajs/testing/bridge/HTMLRunner.scala

import java.time.Duration
import java.util.concurrent.{ExecutionException, Executors, Future as JFuture}
import scala.collection.mutable
import sbt.testing.{Task as SbtTestTask, *}
import ba.sake.deder.*
import ba.sake.deder.toPrettyString
import ba.sake.deder.testing.forked.{ForkRunnerHooks, ForkedTestEnvelope}

type SelectedTest = (className: String, fingerprint: Fingerprint, selector: Selector, explicitlySpecified: Boolean)

/** Runs the tests of one framework in its own way, instead of one sbt test interface task per class. */
trait FrameworkRunner {

  /** False if it can't run these tests: they then run through the sbt test interface. */
  def run(tests: Seq[SelectedTest], frameworkArgs: Seq[String], handler: DederTestEventHandler): Boolean
}

class DederTestRunner(
    testParallelism: Int,
    discoveredTests: Seq[DiscoveredFrameworkTests],
    frameworkOverrides: Map[String, Framework],
    classLoader: ClassLoader,
    logger: TestRunnerLogger,
    forkHooks: Option[ForkRunnerHooks] = None,
    /** Wraps tasks submitted to a non-Ox executor; standalone runners use the identity wrapper. */
    taskContext: Runnable => Runnable = identity,
    isCancelled: () => Boolean = () => false,
    /** By class name of the framework. */
    frameworkRunners: Map[String, FrameworkRunner] = Map.empty
) {

  private val _perClassStats = scala.collection.mutable.Map[String, TestClassStats]()

  /** Per-test-class timing aggregated across all frameworks. Populated during [[run]]. */
  def perClassStats: Map[String, TestClassStats] = _perClassStats.toMap

  def run(options: DederTestOptions): DederTestResults = {
    val startedAt = System.currentTimeMillis()
    val res = if (discoveredTests.isEmpty) {
      logger.warn("No tests found on the classpath.")
      DederTestResults.empty
    } else {
      logger.debug(
        s"Found ${discoveredTests.size} test framework(s): ${discoveredTests.map(_.frameworkName).mkString(", ")}"
      )
      val allResults = discoveredTests.flatMap { t =>
        if t.testClasses.isEmpty then {
          Seq.empty
        } else {
          val testClassNames = t.testClasses.map(_.className)
          val selectedTestClasses =
            filterClasses(t.testClasses, options.testSelectors)
          val framework = frameworkOverrides.getOrElse(
            t.frameworkClassName,
            classLoader.loadClass(t.frameworkClassName).getDeclaredConstructor().newInstance().asInstanceOf[Framework]
          )
          runFramework(framework, frameworkRunners.get(t.frameworkClassName), selectedTestClasses, options.frameworkArgs)
        }
      }
      DederTestResults.aggregate(allResults)
    }
    res
  }

  private def filterClasses(
      testClasses: Seq[DiscoveredFrameworkTest],
      testSelectors: Seq[String]
  ): Seq[SelectedTest] = {
    val testClassNames = testClasses.map(_.className)
    if testSelectors.isEmpty then
      testClasses.map(tc =>
        (
          className = tc.className,
          fingerprint = tc.fingerprint.toSbtFingerprint,
          selector = new SuiteSelector,
          explicitlySpecified = false
        )
      )
    else {
      // Separate class-only selectors (no #) to handle negation via multi-matcher
      val (classOnlySelectors, methodSelectors) = testSelectors.partition(!_.contains("#"))

      // Class-only selectors: use multi-matcher with negation support
      val resultsFromClassOnly =
        if classOnlySelectors.isEmpty then Seq.empty
        else {
          val matchedClassNames = WildcardUtils.getMatches(testClassNames, classOnlySelectors).toSet
          matchedClassNames.toSeq
            .flatMap(name => testClasses.find(_.className == name))
            .map(tc =>
              (
                className = tc.className,
                fingerprint = tc.fingerprint.toSbtFingerprint,
                selector = new SuiteSelector,
                explicitlySpecified = true
              )
            )
        }

      // #method selectors: processed individually (negation not supported for #method)
      val resultsFromMethod = methodSelectors.flatMap { ts =>
        ts.split("#", 2) match {
          case Array(classNameSelector, testSelector) =>
            val mcn = WildcardUtils.getMatches(testClassNames, classNameSelector)
            mcn
              .flatMap { n => testClasses.find(_.className == n) }
              .map(tc =>
                (
                  className = tc.className,
                  fingerprint = tc.fingerprint.toSbtFingerprint,
                  selector = new TestSelector(testSelector),
                  explicitlySpecified = true
                )
              )
          case _ => Seq.empty
        }
      }
      resultsFromClassOnly ++ resultsFromMethod
    }
  }

  private def runFramework(
      framework: Framework,
      customRunner: Option[FrameworkRunner],
      testClasses: Seq[SelectedTest],
      frameworkArgs: Seq[String]
  ): Seq[DederTestResult] = {
    logger.debug(s"Running tests with ${framework.name()}")
    if (testClasses.isEmpty) {
      logger.warn(s"No tests found for ${framework.name()}")
      return Seq.empty
    }
    val handler = DederTestEventHandler(logger, framework.name(), SelectedTestNames.of(testClasses))
    if !customRunner.exists(_.run(testClasses, frameworkArgs, handler)) then
      runWithTestInterface(framework, testClasses, frameworkArgs, handler)

    _perClassStats ++= handler.perClassStats

    handler.results
  }

  private def runWithTestInterface(
      framework: Framework,
      testClasses: Seq[SelectedTest],
      frameworkArgs: Seq[String],
      handler: DederTestEventHandler
  ): Unit = {
    val runner = framework.runner(
      frameworkArgs.toArray,
      Array.empty[String], // remoteArgs
      classLoader
    )
    // One task for all selected tests of a class: they would otherwise run in parallel, and frameworks that can't
    // select tests (e.g. utest) would run the whole class for each of them.
    val (wholeClasses, singleTests) = testClasses.partition(_.selector.isInstanceOf[SuiteSelector])
    val wholeClassNames = wholeClasses.map(_.className).toSet
    val selectorsByClass = singleTests.groupMap(_.className)(_.selector)
    val classesOfSingleTests = singleTests.distinctBy(_.className).filterNot(t => wholeClassNames(t.className))
    val tasks = (wholeClasses ++ classesOfSingleTests).flatMap { selectedTest =>
      val selectors = selectedTest.selector match {
        case suite: SuiteSelector => Seq(suite)
        case _ =>
          selectorsByClass(selectedTest.className).distinct.map {
            case test: TestSelector => TestNameSelector.forFramework(framework.getClass.getName, test.testName())
            case other              => other
          }
      }
      // Per sbt test interface spec, for module classes the framework expects the
      // class name WITHOUT trailing "$". The discovery step already strips it, but
      // this is a safety net in case a framework uses isModule = true.
      val fpIsModule = selectedTest.fingerprint match {
        case sub: SubclassFingerprint  => sub.isModule
        case ann: AnnotatedFingerprint => ann.isModule
        case _                         => false
      }
      val tweakedClassName =
        if fpIsModule then selectedTest.className.stripSuffix("$")
        else selectedTest.className
      val taskDef = new TaskDef(
        tweakedClassName,
        selectedTest.fingerprint,
        selectedTest.explicitlySpecified,
        selectors.toArray
      )
      runner.tasks(Array(taskDef))
    }
    try executeTasks(tasks, handler)
    catch {
      case _: CancelledException =>
        logger.warn("Test run was cancelled.")
    }
    val summary = runner.done()
    if summary.nonEmpty then logger.info(summary)
  }

  private def executeTasks(tasks: Seq[SbtTestTask], handler: DederTestEventHandler): Unit = {
    val capturedNotificationsLogger = OutputCaptureContext.currentNotificationsLogger.get()
    val capturedModuleId = OutputCaptureContext.currentModuleId.get()

    def runOne(task: SbtTestTask): Unit = {
      if isCancelled() then throw CancelledException("Tests execution cancelled")
      val suiteName = task.taskDef().fullyQualifiedName()
      val suiteHandler = handler.forSuite(suiteName)
      val threadId = Thread.currentThread().getId
      if forkHooks.isEmpty then logger.info(s"  ▶ $suiteName")
      forkHooks.foreach { h =>
        h.capture.startSuite(suiteName, handler.showsOutput(suiteName))
        h.reporter.emit(ForkedTestEnvelope.SuiteStarted(suiteName, threadId))
      }
      try {
        // Execute the initial task and any follow-up tasks it returns.
        // Some frameworks (e.g. ScalaCheck) return sub-tasks that must
        // also be executed to collect all test events.
        var remaining = List(task)
        while (remaining.nonEmpty && !isCancelled()) {
          val current = remaining.head
          remaining = remaining.tail
          val next = current.execute(suiteHandler, Array(logger))
          remaining = next.toList ::: remaining
        }
      } finally {
        forkHooks.foreach { h =>
          val captured = h.capture.finishSuite()
          h.reporter.emit(ForkedTestEnvelope.SuiteCompleted(suiteName, threadId, captured))
        }
      }
    }

    if testParallelism <= 1 then {
      try tasks.foreach(runOne)
      catch {
        case _: CancelledException =>
          logger.warn("Cancelling remaining tests...")
      }
    } else {
      val executor = Executors.newFixedThreadPool(testParallelism)
      try {
        val futures: Seq[JFuture[?]] = tasks.map { task =>
          val taskRunnable = taskContext((() => {
            if (capturedNotificationsLogger != null) {
              OutputCaptureContext.currentNotificationsLogger.set(capturedNotificationsLogger)
              OutputCaptureContext.currentModuleId.set(capturedModuleId)
            }
            try runOne(task)
            finally {
              OutputCaptureContext.currentNotificationsLogger.remove()
              OutputCaptureContext.currentModuleId.remove()
            }
          }): Runnable)
          executor.submit(taskRunnable)
        }
        try futures.foreach(_.get())
        catch {
          case e: ExecutionException =>
            Option(e.getCause) match {
              case Some(_: CancelledException) =>
                logger.warn("Cancelling remaining tests...")
                futures.foreach(_.cancel(true))
              case Some(cause) => throw cause
              case None        => throw e
            }
        }
      } finally {
        executor.shutdown()
      }
    }
  }
}

/** Names of the tests selected one by one, e.g. with `MySuite#my test`. Classes that run whole are not in the map. */
class SelectedTestNames private (byClass: Map[String, Set[String]]) {

  def isWholeClass(suiteName: String): Boolean = !byClass.contains(DederTestNames.normalizeSuiteName(suiteName))

  def contains(suiteName: String, testCaseName: String): Boolean =
    byClass.get(DederTestNames.normalizeSuiteName(suiteName)).forall { selected =>
      // the name in events can have the suite too
      val name = testCaseName.stripPrefix(s"$suiteName.").stripPrefix(s"$suiteName#")
      // JUnit methods can be selected without their parameters
      selected.exists(s => name == s || name.startsWith(s"$s("))
    }
}

object SelectedTestNames {
  val All: SelectedTestNames = new SelectedTestNames(Map.empty)

  def of(tests: Seq[SelectedTest]): SelectedTestNames =
    new SelectedTestNames(
      tests
        .groupMap(t => DederTestNames.normalizeSuiteName(t.className))(_.selector)
        .collect { case (cls, selectors) if selectors.forall(_.isInstanceOf[TestSelector]) =>
          cls -> selectors.collect { case s: TestSelector => s.testName() }.toSet
        }
    )
}

object DederTestEventHandler {

  /** In one test JVM, for each framework. When more tests fail, it is often for the same reason. */
  val MaxDetailedFailures = 20
}

class DederTestEventHandler(
    logger: TestRunnerLogger,
    frameworkName: String,
    selectedTests: SelectedTestNames = SelectedTestNames.All
) extends EventHandler {
  private val stateLock = new AnyRef
  private val _results = mutable.ArrayBuffer[DederTestResult]()
  private val failuresCount = new java.util.concurrent.atomic.AtomicInteger(0)
  private val _classStats = mutable.Map[String, TestClassStats]()

  /** Handler for the events of one suite's task. The suite name can't be taken from the event:
    * munit on Scala.js/Native puts the test name in `fullyQualifiedName`, and those events
    * arrive on the test adapter's receiver thread, not the thread that runs the task. */
  def forSuite(suiteName: String): EventHandler = event => handleEvent(event, suiteName)

  /** Whether to show a line that the framework prints. munit prints a line for each test that is not selected, as ignored. */
  def showsOutput(suiteName: String): String => Boolean =
    if frameworkName != "munit" || selectedTests.isWholeClass(suiteName) then _ => true
    else line => !line.replaceAll("\u001b\\[[;\\d]*m", "").startsWith("==> i ")

  def handle(event: Event): Unit =
    handleEvent(event, DederTestNames.normalizeSuiteName(event.fullyQualifiedName()))

  private def handleEvent(event: Event, suiteName: String): Unit = {
    val testCaseName = DederTestNames.withoutLoneSurrogates(event.selector() match {
      case s: TestSelector       => s.testName()
      case s: NestedTestSelector => s.testName()
      case _: SuiteSelector      => suiteName
      case _                     => suiteName
    })
    val testName =
      if frameworkName == "Jupiter" &&
        testCaseName != suiteName &&
        !testCaseName.startsWith(s"$suiteName#")
      then s"$suiteName#$testCaseName"
      else testCaseName
    val duration = Duration.ofMillis(event.duration())
    val eventThrowable = Option.when(event.throwable().isDefined)(event.throwable().get())
    val failure = eventThrowable.map(DederTestFailure.fromThrowable)
    val testStatus = DederTestStatus.fromSbt(event.status())

    val statusOpt = event.status() match {
      case Status.Failure  => Some(fansi.Color.Red("FAILED \uD83D\uDD34"))
      case Status.Error    => Some(fansi.Color.Red("FAILED \uD83D\uDD34"))
      case Status.Skipped  => Some(fansi.Color.LightYellow("SKIPPED 🚫"))
      case Status.Ignored  => Some(fansi.Color.LightYellow("SKIPPED 🚫"))
      case Status.Canceled => Some(fansi.Color.LightYellow("SKIPPED 🚫"))
      case Status.Pending  => Some(fansi.Color.LightYellow("SKIPPED 🚫"))
      case Status.Success  => None // frameworks print their own pass lines
    }
    val isFailure = testStatus == DederTestStatus.Failure || testStatus == DederTestStatus.Error
    // a skipped test can have an exception too, e.g. of a failed assumption: that's its reason, not an error
    val skipReason = eventThrowable
      .filterNot(_ => isFailure)
      .flatMap(t => Option(t.getMessage))
      .flatMap(_.linesIterator.map(_.trim).find(_.nonEmpty))
      .fold("")(reason => s" ; ${DederTestNames.forConsole(reason)}")
    statusOpt.foreach { status =>
      val line = s"$status ${DederTestNames.forConsole(testName)} ; took ${duration.toPrettyString}$skipReason"
      if isFailure then {
        // All in one message: otherwise other tests and the app's output get in between, and the log level can hide the name
        def details = eventThrowable.toSeq.flatMap { t =>
          Seq(s"  ${t.getMessage}") ++
            (if shouldLogStackTrace(t) then t.getStackTrace.take(10).map(frame => s"    at $frame").toSeq else Seq.empty)
        }
        val failureNumber = failuresCount.incrementAndGet()
        if failureNumber <= DederTestEventHandler.MaxDetailedFailures then logger.error((Seq(line) ++ details).mkString("\n"))
        else {
          if failureNumber == DederTestEventHandler.MaxDetailedFailures + 1 then
            logger.error(s"${failureNumber - 1} tests failed already, showing only the names of the next ones. Run one of them to see why it fails.")
          logger.error(line)
        }
      } else if selectedTests.contains(suiteName, testCaseName) then logger.test(line)
    }

    val result = DederTestResult(
      name = testName,
      suiteName = suiteName,
      testCaseName = testCaseName,
      status = testStatus,
      duration = event.duration(),
      failure = failure
    )
    stateLock.synchronized {
      _results += result
      val existing = _classStats.getOrElse(suiteName, TestClassStats(0L, "passed", 0L))
      val newStatus =
        if isFailure then "failed"
        else existing.lastStatus
      _classStats.update(
        suiteName,
        TestClassStats(
          durationMs = existing.durationMs + event.duration(),
          lastStatus = newStatus,
          lastRunEpochMs = System.currentTimeMillis()
        )
      )
    }
  }

  def results: Seq[DederTestResult] = stateLock.synchronized(_results.toVector)

  def perClassStats: Map[String, TestClassStats] = stateLock.synchronized(_classStats.toMap)

  private def shouldLogStackTrace(t: Throwable): Boolean =
    logger.showStackTraces && !isScalaJsMappedFailure(t)

  private def isScalaJsMappedFailure(t: Throwable): Boolean = {
    val message = Option(t.getMessage).getOrElse("")
    message.contains(".scala:") &&
    t.getStackTrace.exists { line =>
      Option(line.getFileName).exists(_.endsWith("main.js"))
    }
  }
}
