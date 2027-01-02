package ba.sake.deder.testing

import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import sbt.testing.{
  Event,
  EventHandler,
  Fingerprint,
  Framework,
  Logger,
  OptionalThrowable,
  Runner,
  Selector,
  Status,
  SubclassFingerprint,
  SuiteSelector,
  Task as SbtTestTask,
  TaskDef,
  TestSelector
}
import ba.sake.tupson.{*, given}
import ba.sake.deder.core.{ProjectContext, RequestContext, ServerNotification, ServerNotificationsLogger}

class DederTestRunnerSuite extends munit.FunSuite {

  test("results with half a surrogate pair in a test's name or failure can be written") {
    val logger = new DederTestLogger(ServerNotificationsLogger(_ => ()), "test")
    val handler = new DederTestEventHandler(logger, "Jupiter")
    def event(name: String, error: Option[Throwable]) = new Event {
      override def fullyQualifiedName(): String = "MySuite"
      override def fingerprint(): Fingerprint = null
      override def selector(): Selector = new TestSelector(name)
      override def status(): Status = if error.isDefined then Status.Failure else Status.Success
      override def throwable(): OptionalThrowable = error.fold(new OptionalThrowable())(new OptionalThrowable(_))
      override def duration(): Long = 1
    }
    handler.handle(event("lone \ud834", None))
    handler.handle(event("pair \ud834\udf06", Some(new RuntimeException("got \udf06"))))

    val payload = forked.ForkedTestResultsPayload(DederTestResults.aggregate(handler.results), handler.perClassStats)
    val out = new java.io.ByteArrayOutputStream()
    payload.writeJson(out)
    val cases = out.toByteArray.parseJson[forked.ForkedTestResultsPayload].results.suites.flatMap(_.testCases)
    assertEquals(cases.map(_.name).toSet, Set("lone \ufffd", "pair \ud834\udf06"))
    assertEquals(cases.flatMap(_.failure).flatMap(_.message), Seq("got \ufffd"))
  }

  /** Runs one event of `MySuite` and returns what was logged, and the results. */
  private def handleEvent(name: String, testStatus: Status, error: Option[Throwable]) = {
    val logs = new ConcurrentLinkedQueue[ServerNotification.Log]()
    val logger = new DederTestLogger(
      ServerNotificationsLogger {
        case log: ServerNotification.Log => logs.add(log)
        case _                           => ()
      },
      "test"
    )
    val handler = new DederTestEventHandler(logger, "Jupiter")
    handler.handle(new Event {
      override def fullyQualifiedName(): String = "MySuite"
      override def fingerprint(): Fingerprint = null
      override def selector(): Selector = new TestSelector(name)
      override def status(): Status = testStatus
      override def throwable(): OptionalThrowable = error.fold(new OptionalThrowable())(new OptionalThrowable(_))
      override def duration(): Long = 1
    })
    (logs.toArray(Array.empty[ServerNotification.Log]).toSeq, handler.results)
  }

  test("a skipped test is logged in one line with its reason, without a stack trace") {
    val (logs, _) = handleEvent("needsDocker", Status.Canceled, Some(new RuntimeException("no docker\nmore details")))
    assertEquals(logs.map(_.level), Seq(ServerNotification.LogLevel.INFO))
    assert(logs.head.message.contains("MySuite#needsDocker"), logs)
    assert(logs.head.message.endsWith(" ; no docker"), logs)

    val (logsWithoutReason, _) = handleEvent("rejected", Status.Canceled, Some(new RuntimeException()))
    assertEquals(logsWithoutReason.size, 1)
    assert(!logsWithoutReason.head.message.contains("null"), logsWithoutReason)
  }

  test("a failed test is logged with its message and stack trace") {
    val (logs, _) = handleEvent("fails", Status.Failure, Some(new RuntimeException("boom")))
    val errors = logs.filter(_.level == ServerNotification.LogLevel.ERROR).map(_.message)
    // in one message with its name, so that nothing gets in between
    assertEquals(errors.size, 1)
    assert(errors.head.linesIterator.next().contains("MySuite#fails"), logs)
    assert(errors.head.contains("\n  boom\n    at "), logs)
  }

  test("a huge test name is shortened in the log, but not in the results") {
    val name = "test():[1] " + "x" * 5000
    val (logs, results) = handleEvent(name, Status.Skipped, None)
    assert(logs.head.message.contains("MySuite#test():[1] xxx"), logs)
    assert(logs.head.message.length < 300, logs)
    assertEquals(results.map(_.testCaseName), Seq(name))
  }

  test("forConsole keeps the suite name and doesn't split surrogate pairs") {
    assertEquals(DederTestNames.forConsole("MySuite#short"), "MySuite#short")
    val suite = "a" * 300
    assertEquals(DederTestNames.forConsole(s"$suite#${"x" * 200}"), s"$suite#${"x" * 200}")
    assertEquals(DederTestNames.forConsole(s"$suite#${"x" * 201}"), s"$suite#${"x" * 200}…")
    assertEquals(DederTestNames.forConsole("x" * 199 + "\ud834\udf06"), "x" * 199 + "…")
  }

  test("testParallelism=1 runs tasks serially on the calling thread") {
    val threadIds = ConcurrentHashMap.newKeySet[Long]()
    val framework = FakeFramework(taskCount = 5, onExecute = () => {
      threadIds.add(Thread.currentThread().getId)
    })

    val runner = buildRunner(framework, testParallelism = 1)
    runner.run(DederTestOptions(testSelectors = Seq.empty))

    val callingThreadId = Thread.currentThread().getId
    assertEquals(threadIds.size, 1, s"expected all tasks on one thread; got $threadIds")
    assertEquals(threadIds.iterator.next(), callingThreadId)
  }

  test("testParallelism=4 runs tasks on at most 4 threads and allows overlap") {
    val threadIds = ConcurrentHashMap.newKeySet[Long]()
    val overlapLatch = new CountDownLatch(4)

    // Each task counts down the latch, then waits up to 5s for others to reach the same
    // point. If parallelism actually happens, all 4 reach zero and proceed; if serial, the
    // first task never sees the count drop below 3 and times out (making the test fail).
    val framework = FakeFramework(taskCount = 8, onExecute = () => {
      threadIds.add(Thread.currentThread().getId)
      overlapLatch.countDown()
      val reached = overlapLatch.await(5, TimeUnit.SECONDS)
      assert(reached, "tasks did not run in parallel within 5s")
    })

    val runner = buildRunner(framework, testParallelism = 4)
    runner.run(DederTestOptions(testSelectors = Seq.empty))

    assert(threadIds.size >= 2, s"expected multiple threads; got $threadIds")
    assert(threadIds.size <= 4, s"expected at most 4 threads; got $threadIds")
  }

  test("parallel tasks preserve captured project and request context") {
    val root = os.temp.dir()
    val expectedRequestId = "parallel-request"
    val observedRoots = ConcurrentHashMap.newKeySet[os.Path]()
    val observedRequestIds = ConcurrentHashMap.newKeySet[String]()
    val framework = FakeFramework(taskCount = 12, onExecute = () => {
      observedRoots.add(ProjectContext.requireCurrent.projectRootDir)
      observedRequestIds.add(RequestContext.current.get().requestId)
    })
    val expectedRequest = RequestContext(requestId = expectedRequestId)

    ProjectContext.run(ProjectContext(root)) {
      RequestContext.current.supervisedWhere(expectedRequest) {
        val projectContext = ProjectContext.requireCurrent
        val taskContext: Runnable => Runnable = task => () => {
          ProjectContext.run(projectContext) {
            RequestContext.current.supervisedWhere(expectedRequest) {
              task.run()
            }
          }
        }
        val runner = buildRunner(framework, testParallelism = 4, taskContext = taskContext)
        val results = runner.run(DederTestOptions(testSelectors = Seq.empty))

        assertEquals(results.total, 12)
        assertEquals(observedRoots.toArray.toSeq, Seq(root))
        assertEquals(observedRequestIds.toArray.toSeq, Seq(expectedRequestId))
      }
    }
  }

  test("parallel event collection retains every result and class statistic") {
    val taskCount = 200
    val eventNumber = new AtomicInteger(0)
    val overlapLatch = new CountDownLatch(8)
    val framework = new FakeFramework(
      taskCount = taskCount,
      onExecute = () => {
        overlapLatch.countDown()
        assert(overlapLatch.await(5, TimeUnit.SECONDS), "same-suite tasks did not run concurrently")
      },
      classNameForTask = _ => "fake.Shared",
      nextEvent = () => {
        val index = eventNumber.getAndIncrement()
        if index == 0 then (Status.Failure, 7L) else (Status.Success, 3L)
      }
    )
    val runner = buildRunner(framework, testParallelism = 8)

    val results = runner.run(DederTestOptions(testSelectors = Seq.empty))

    assertEquals(results.total, taskCount)
    assertEquals(results.passed, taskCount - 1)
    assertEquals(results.failed, 1)
    assertEquals(results.errors, 0)
    assertEquals(results.suites.size, 1)
    assertEquals(results.suites.head.testCases.size, taskCount)
    val stats = runner.perClassStats
    assertEquals(stats.size, 1)
    assertEquals(stats("fake.Shared").durationMs, 7L + (taskCount - 1) * 3L)
    assertEquals(stats("fake.Shared").lastStatus, "failed")
  }

  test("method selector does not also run the entire suite") {
    val executed = new AtomicInteger(0)
    val framework = FakeFramework(
      taskCount = 2,
      onExecute = () => {
        executed.incrementAndGet()
      }
    )
    val runner = buildRunner(framework, testParallelism = 1)

    val results = runner.run(DederTestOptions(testSelectors = Seq("fake.Task0#selectedTest")))

    assertEquals(executed.get(), 1)
    assertEquals(results.total, 1)
    assertEquals(results.suites.map(_.name), Seq("fake.Task0"))
  }

  test("selected tests of a class run in one task") {
    val executed = new AtomicInteger(0)
    val framework = FakeFramework(taskCount = 2, onExecute = () => executed.incrementAndGet())
    def run(selectors: String*) = {
      executed.set(0)
      buildRunner(framework, testParallelism = 4).run(DederTestOptions(testSelectors = selectors))
      executed.get()
    }
    assertEquals(run("fake.Task0#one", "fake.Task0#issue #2"), 1)
    assertEquals(run("fake.Task0#one", "fake.Task1#one"), 2)
    assertEquals(run("fake.Task0", "fake.Task0#one"), 1)
  }

  test("munit runs only the selected tests, whatever characters their names have") {
    val framework = new munit.Framework
    val logs = new ConcurrentLinkedQueue[String]()
    def run(testNames: String*) = {
      logs.clear()
      val logger = DederTestLogger(
        ServerNotificationsLogger {
          case log: ServerNotification.Log => logs.add(fansi.Str(log.message).plainText)
          case _                           => ()
        },
        "test-module"
      )
      val suite = classOf[SpecialTestNames].getName
      val testClass = DiscoveredFrameworkTest(suite, JsonableFingerprint.Subclass("munit.Suite", false, true))
      val runner = new DederTestRunner(
        testParallelism = 1,
        discoveredTests = Seq(DiscoveredFrameworkTests(framework.name(), framework.getClass.getName, Seq(testClass))),
        frameworkOverrides = Map(framework.getClass.getName -> framework),
        classLoader = getClass.getClassLoader,
        logger = logger
      )
      val results = runner.run(DederTestOptions(testSelectors = testNames.map(name => s"$suite#$name")))
      results.suites.flatMap(_.testCases).filter(_.status == DederTestStatus.Success).map(_.name.stripPrefix(s"$suite.")).toSet
    }
    SpecialTestNames.names.foreach(name => assertEquals(run(name), Set(name)))
    assertEquals(run("a, b", "x|y"), Set("a, b", "x|y"))
    // munit reports the others as ignored
    val messages = logs.toArray(Array.empty[String]).toSeq
    assert(!messages.exists(_.contains("SKIPPED")), messages)
  }

  test("lines that munit prints for tests that are not selected are hidden") {
    def isShown(selector: Selector, line: String) = {
      val tests = Seq((className = "MySuite", fingerprint = null: Fingerprint, selector = selector, explicitlySpecified = true))
      val logger = new DederTestLogger(ServerNotificationsLogger(_ => ()), "test")
      new DederTestEventHandler(logger, "munit", SelectedTestNames.of(tests)).showsOutput("MySuite")(line)
    }
    val ignored = "\u001b[33m==> i MySuite.other ignored\u001b[0m 0.0s\n"
    assert(!isShown(new TestSelector("mine"), ignored))
    assert(isShown(new TestSelector("mine"), "  + mine 0.1s\n"))
    assert(isShown(new SuiteSelector, ignored))
  }

  test("only the first failures have details") {
    val logs = new ConcurrentLinkedQueue[String]()
    val logger = new DederTestLogger(
      ServerNotificationsLogger {
        case log: ServerNotification.Log => logs.add(log.message)
        case _                           => ()
      },
      "test"
    )
    val handler = new DederTestEventHandler(logger, "Jupiter")
    (1 to 30).foreach { i =>
      handler.handle(new Event {
        override def fullyQualifiedName(): String = "MySuite"
        override def fingerprint(): Fingerprint = null
        override def selector(): Selector = new TestSelector(s"test$i")
        override def status(): Status = Status.Failure
        override def throwable(): OptionalThrowable = new OptionalThrowable(new RuntimeException("boom"))
        override def duration(): Long = 1
      })
    }
    val messages = logs.toArray(Array.empty[String]).toSeq
    assertEquals(messages.count(_.contains("boom")), DederTestEventHandler.MaxDetailedFailures)
    assertEquals(messages.count(_.contains("MySuite#test")), 30)
    assertEquals(handler.results.flatMap(_.failure).size, 30)
  }

  test("the selected name also matches its part before the first parenthesis, which older versions of munit compare") {
    val regex = TestNameSelector.forFramework("munit.Framework", "f (1)").asInstanceOf[TestSelector].testName
    assertEquals(Seq("f (1)", "f ", "f (2)", "f").map(_.matches(regex)), Seq(true, true, false, false))
  }

  test("the whole class runs for a specs2 test in a section") {
    val specs2 = "org.specs2.runner.Specs2Framework"
    assertEquals(TestNameSelector.forFramework(specs2, "A list should::add"), new SuiteSelector)
    assertEquals(TestNameSelector.forFramework(specs2, "add"), new TestSelector("add"))
    assertEquals(TestNameSelector.forFramework("utest.runner.Framework", "a::b"), new TestSelector("a::b"))
  }

  // TODO move to "bootstrapped" tests? build test-runner and then do these tests
  test("runner preserves suite data for JUnit XML reporting") {
    val runner = buildRunner(FakeFramework(taskCount = 2, onExecute = () => ()), testParallelism = 1)

    val results = runner.run(DederTestOptions(testSelectors = Seq.empty))

    assertEquals(results.total, 2)
    assertEquals(results.suites.map(_.name).sorted, Seq("fake.Task0", "fake.Task1"))
    assert(results.suites.forall(_.testCases.size == 1))
    assertEquals(results.suites.head.testCases.head.classname, results.suites.head.name)
  }

  test("isCancelled=true from start: no tasks execute, returns empty results") {
    val executed = new java.util.concurrent.atomic.AtomicInteger(0)
    val framework = new FakeFramework(taskCount = 4, onExecute = () => {
      executed.incrementAndGet()
    })

    val runner = buildCancellableRunner(framework, testParallelism = 1, isCancelled = () => true)
    val results = runner.run(DederTestOptions(testSelectors = Seq.empty))

    assertEquals(executed.get(), 0, "no tasks should execute when cancelled from start")
    assertEquals(results.total, 0)
  }

  test("isCancelled after first task: partial results returned") {
    val executed = new java.util.concurrent.atomic.AtomicInteger(0)
    var cancelled = false
    val latch = new CountDownLatch(1)
    val startedLatch = new CountDownLatch(1)

    val framework = new FakeFramework(taskCount = 4, onExecute = () => {
      val n = executed.incrementAndGet()
      if (n == 1) {
        startedLatch.countDown()
        latch.await(5, TimeUnit.SECONDS)
      }
    })

    val runner = buildCancellableRunner(framework, testParallelism = 1, isCancelled = () => cancelled)
    val runnerThread = new Thread((() => runner.run(DederTestOptions(testSelectors = Seq.empty))): Runnable)
    runnerThread.start()

    assert(startedLatch.await(5, TimeUnit.SECONDS), "first task should have started")
    cancelled = true
    latch.countDown()

    runnerThread.join(5000)
    assert(!runnerThread.isAlive(), "runner should have exited after cancellation")

    assertEquals(executed.get(), 1, "only the in-flight task should complete")
  }

  test("parallel cancellation reads the captured request context on workers") {
    val root = os.temp.dir()
    val expectedRequest = RequestContext(requestId = "cancel-request")
    val taskStarted = new CountDownLatch(1)
    val releaseTask = new CountDownLatch(1)
    val cancelled = new AtomicBoolean(false)
    val sawRequestContext = new AtomicBoolean(false)
    val framework = FakeFramework(taskCount = 4, onExecute = () => {
      assertEquals(RequestContext.current.get().requestId, expectedRequest.requestId)
      taskStarted.countDown()
      assert(releaseTask.await(5, TimeUnit.SECONDS), "test task was not released")
    })

    ProjectContext.run(ProjectContext(root)) {
      RequestContext.current.supervisedWhere(expectedRequest) {
        val projectContext = ProjectContext.requireCurrent
        val taskContext: Runnable => Runnable = task => () => {
          ProjectContext.run(projectContext) {
            RequestContext.current.supervisedWhere(expectedRequest) {
              task.run()
            }
          }
        }
        val runner = buildCancellableRunner(
          framework,
          testParallelism = 2,
          isCancelled = () => {
            if RequestContext.current.get().requestId == expectedRequest.requestId then
              sawRequestContext.set(true)
            cancelled.get()
          },
          taskContext = taskContext
        )
        val runnerThread = Thread.ofVirtual().start((() => runner.run(DederTestOptions(testSelectors = Seq.empty))): Runnable)

        assert(taskStarted.await(5, TimeUnit.SECONDS), "a worker task should have started")
        cancelled.set(true)
        releaseTask.countDown()

        runnerThread.join(5000)
        assert(!runnerThread.isAlive(), "runner should have exited after cancellation")
        assert(sawRequestContext.get(), "cancellation callback should observe the request context")
      }
    }
  }

  test("events reported from another thread with test names as fqn are grouped by the task's suite") {
    // like munit on Scala.js/Native: events come from the adapter's receiver thread, with
    // fullyQualifiedName and TestSelector both set to "<suite>.<test name>"
    val jsLike = new FakeFramework(
      taskCount = 2,
      onExecute = () => (),
      eventsFor = td =>
        Seq("passes", "fails").map { name =>
          val testName = s"${td.fullyQualifiedName()}.$name"
          fakeEvent(td, testName, new TestSelector(testName), if name == "fails" then Status.Failure else Status.Success)
        },
      emitOnOtherThread = true
    )
    val results = buildRunner(jsLike, testParallelism = 1).run(DederTestOptions(testSelectors = Seq.empty))

    assertEquals(results.suites.map(_.name), Seq("fake.Task0", "fake.Task1"))
    assertEquals(
      results.suites.map(_.testCases.map(_.name)),
      Seq(Seq("fake.Task0.fails", "fake.Task0.passes"), Seq("fake.Task1.fails", "fake.Task1.passes"))
    )
    assertEquals(results.suitesTotal, 2)
    assertEquals(results.failed, 2)
  }

  // --- helpers ---

  private def fakeEvent(td: TaskDef, fqn: String, testSelector: Selector, testStatus: Status, testDuration: Long = 0L): Event =
    new Event {
      override def fullyQualifiedName(): String = fqn
      override def fingerprint(): Fingerprint = td.fingerprint()
      override def selector(): Selector = testSelector
      override def status(): Status = testStatus
      override def throwable(): OptionalThrowable = new OptionalThrowable()
      override def duration(): Long = testDuration
    }

  private def buildCancellableRunner(
      framework: Framework,
      testParallelism: Int,
      isCancelled: () => Boolean,
      taskContext: Runnable => Runnable = identity
  ): DederTestRunner = {
    val notifications = new ConcurrentLinkedQueue[ServerNotification]()
    val logger = DederTestLogger(ServerNotificationsLogger(n => notifications.add(n)), "test-module")
    val discovered = Seq(
      DiscoveredFrameworkTests(
        frameworkName = framework.name(),
        frameworkClassName = framework.getClass.getName,
        testClasses = framework match {
          case f: FakeFramework =>
            (0 until f.taskCount).map(i =>
              DiscoveredFrameworkTest(
                className = f.classNameForTask(i),
                fingerprint = JsonableFingerprint.Subclass("java.lang.Object", false, false)
              )
            )
          case _ => Seq.empty
        }
      )
    )
    new DederTestRunner(
      testParallelism = testParallelism,
      discoveredTests = discovered,
      frameworkOverrides = Map(framework.getClass.getName -> framework),
      classLoader = getClass.getClassLoader,
      logger = logger,
      taskContext = taskContext,
      isCancelled = isCancelled
    )
  }

  private def buildRunner(
      framework: Framework,
      testParallelism: Int,
      taskContext: Runnable => Runnable = identity
  ): DederTestRunner = {
    val notifications = new ConcurrentLinkedQueue[ServerNotification]()
    val logger = DederTestLogger(ServerNotificationsLogger(n => notifications.add(n)), "test-module")
    val discovered = Seq(
      DiscoveredFrameworkTests(
        frameworkName = framework.name(),
        frameworkClassName = framework.getClass.getName,
        testClasses = framework match {
          case f: FakeFramework =>
            (0 until f.taskCount).map(i =>
              DiscoveredFrameworkTest(
                className = f.classNameForTask(i),
                fingerprint = JsonableFingerprint.Subclass("java.lang.Object", false, false)
              )
            )
          case _ => Seq.empty
        }
      )
    )
    new DederTestRunner(
      testParallelism = testParallelism,
      discoveredTests = discovered,
      frameworkOverrides = Map(framework.getClass.getName -> framework),
      classLoader = getClass.getClassLoader,
      logger = logger,
      taskContext = taskContext
    )
  }

  private class FakeFramework(
      val taskCount: Int,
      val onExecute: () => Unit,
      val classNameForTask: Int => String = i => s"fake.Task$i",
      val nextEvent: () => (Status, Long) = () => (Status.Success, 0L),
      val eventsFor: TaskDef => Seq[Event] = null,
      val emitOnOtherThread: Boolean = false
  ) extends Framework {
    override def name(): String = "fake"
    override def fingerprints(): Array[Fingerprint] = Array(
      new SubclassFingerprint {
        override def superclassName(): String = "java.lang.Object"
        override def isModule: Boolean = false
        override def requireNoArgConstructor(): Boolean = false
      }
    )
    override def runner(runnerArgs: Array[String], runnerRemoteArgs: Array[String], cl: ClassLoader): Runner =
      new Runner {
        override def args(): Array[String] = runnerArgs
        override def remoteArgs(): Array[String] = runnerRemoteArgs
        override def done(): String = ""
        override def tasks(taskDefs: Array[TaskDef]): Array[SbtTestTask] =
          taskDefs.map(td => FakeTask(td, onExecute, nextEvent, eventsFor, emitOnOtherThread))
      }
  }

  private object FakeFramework {
    def apply(taskCount: Int, onExecute: () => Unit): FakeFramework =
      new FakeFramework(taskCount, onExecute)
  }

  private class FakeTask(
      td: TaskDef,
      onExecute: () => Unit,
      nextEvent: () => (Status, Long),
      eventsFor: TaskDef => Seq[Event],
      emitOnOtherThread: Boolean
  ) extends SbtTestTask {
    override def tags(): Array[String] = Array.empty
    override def taskDef(): TaskDef = td
    override def execute(handler: EventHandler, loggers: Array[Logger]): Array[SbtTestTask] = {
      onExecute()
      val events =
        if eventsFor != null then eventsFor(td)
        else {
          val (testStatus, testDuration) = nextEvent()
          val selector = td.selectors().headOption.getOrElse(new SuiteSelector)
          Seq(fakeEvent(td, td.fullyQualifiedName(), selector, testStatus, testDuration))
        }
      val emit: Runnable = () => events.foreach(handler.handle)
      if emitOnOtherThread then Thread.ofPlatform().start(emit).join() else emit.run()
      Array.empty
    }
  }
}

object SpecialTestNames {
  val names: Seq[String] = Seq("a", "a, b", "a * b.c", "x|y", "a [b]", "a $b", "\"q\" ünï ^+?{1}", "f (1) [c]", "f (2)")
}

class SpecialTestNames extends munit.FunSuite {
  SpecialTestNames.names.foreach(name => test(name) {})
}
