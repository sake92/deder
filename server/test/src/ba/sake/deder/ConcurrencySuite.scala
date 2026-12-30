package ba.sake.deder

import java.util.UUID
import scala.util.Random
import ba.sake.deder.coretasks.*
import ba.sake.deder.project.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.publish.PublishTasks
import ba.sake.deder.graalvm.GraalVmNativeImageTasks
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider

class ConcurrencySuite extends munit.FunSuite {

  private def noopInternals: DederProjectInternalsImpl =
    val sdk = OpenTelemetrySdk
      .builder()
      .setMeterProvider(SdkMeterProvider.builder().build())
      .build()
    DederProjectInternalsImpl(sdk.getMeter("test"), CacheStatsRegistry())

  private var testProjectDir: os.Path = scala.compiletime.uninitialized
  private def activeProjectContext: ProjectContext = ProjectContext(testProjectDir)

  val coreTasks = CoreTasks()
  val runTasks = RunTasks(coreTasks)
  val publishTasks = PublishTasks(coreTasks)
  val scalaJsTasks = scalajs.ScalaJsTasks(coreTasks)
  val scalaNativeTasks = scalanative.ScalaNativeTasks(coreTasks)
  val graalvmNativeImageTasks = GraalVmNativeImageTasks(coreTasks)

  override def beforeAll(): Unit = {
    testProjectDir = RepoRoot.path / "server/test/resources/sample-projects/multi"
  }

  test("executeTask should guard against concurrent executions of the same task") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    var globalVar = 0
    val task1 = TaskBuilder
      .make[String](name = "task1", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.compileTask)
      .build { _ =>
        Thread.sleep(Random.nextInt(10))
        globalVar += 1
        ""
      }
    tasksRegistry.add(task1)
    val dederExecutorService = java.util.concurrent.Executors.newFixedThreadPool(8)

    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
      coreTasks,
      publishTasks,
      scalaJsTasks,
      scalaNativeTasks,
      tasksRegistry,
      Int.MaxValue,
      0,
      0L,
      () => (),
      configFile = testProjectDir / "deder.pkl",
      internals = noopInternals
      )
    }
    val serverNotificationsLogger = new ServerNotificationsLogger(_ => ())
    // simulate clients calling "task1" concurrently
    val clientsCount = 10
    val clientExecutorService = java.util.concurrent.Executors.newFixedThreadPool(32)
    val clientFutures = (1 to clientsCount).map { _ =>
      clientExecutorService.submit(() =>
        ProjectContext.run(activeProjectContext) {
          val ctx = RequestContext(clientId = UUID.randomUUID().toString, requestId = UUID.randomUUID().toString)
          state.executeTasks(
            ctx.requestId,
            CallerType.Cli,
            Seq("common"),
            "task1",
            Seq.empty,
            false,
            serverNotificationsLogger,
            false
          )
        }
      )
    }
    clientFutures.foreach(_.get()) // wait for all clients to finish
    clientExecutorService.shutdown()
    dederExecutorService.shutdown()
    assertEquals(globalVar, clientsCount)
  }

  test("executeTask should serialize locks by task instance id") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    var globalVar = 0
    val task1 = TaskBuilder
      .make[String](name = "task1", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.compileTask)
      .build { _ =>
        Thread.sleep(Random.nextInt(10))
        globalVar += 1
        ""
      }
    val task2 = TaskBuilder
      .make[String](name = "task2", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(task1)
      .build { _ =>
        Thread.sleep(Random.nextInt(10))
        globalVar += 1
        ""
      }
    tasksRegistry.add(task1)
    tasksRegistry.add(task2)
    val dederExecutorService = java.util.concurrent.Executors.newFixedThreadPool(8)
    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
      coreTasks,
      publishTasks,
      scalaJsTasks,
      scalaNativeTasks,
      tasksRegistry,
      Int.MaxValue,
      0,
      0L,
      () => (),
      configFile = testProjectDir / "deder.pkl",
      internals = noopInternals
      )
    }
    val serverNotificationsLogger = new ServerNotificationsLogger(_ => ())
    // simulate clients calling random tasks concurrently
    val taskNames = Seq("compile", "sources", "javacOptions")
    val clientsCount = 100
    val clientExecutorService = java.util.concurrent.Executors.newFixedThreadPool(32)
    val clientFutures = (1 to clientsCount).map { i =>
      clientExecutorService.submit(() =>
        ProjectContext.run(activeProjectContext) {
          // half of the clients always call "task2", the other half random tasks
          val taskName = if i % 2 == 0 then "task2" else taskNames(Random.nextInt(taskNames.length))
          val ctx = RequestContext(clientId = UUID.randomUUID().toString, requestId = UUID.randomUUID().toString)
          state.executeTasks(
            ctx.requestId,
            CallerType.Cli,
            Seq("common"),
            taskName,
            Seq.empty,
            false,
            serverNotificationsLogger,
            false
          )
        }
      )
    }
    clientFutures.foreach(_.get()) // wait for all clients to finish
    clientExecutorService.shutdown()
    dederExecutorService.shutdown()
    // count gets incremented by task1+task2
    assertEquals(globalVar, clientsCount)
  }

  // Fails (hangs until the timeout) if requests take their task locks in different orders.
  test("requests with overlapping tasks in many modules don't deadlock") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    val task1 = TaskBuilder
      .make[String](name = "task1", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ => "" }
    val task2 = TaskBuilder
      .make[String](name = "task2", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(task1)
      .build { _ => "" }
    tasksRegistry.add(task1)
    tasksRegistry.add(task2)
    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
        coreTasks,
        publishTasks,
        scalaJsTasks,
        scalaNativeTasks,
        tasksRegistry,
        Int.MaxValue,
        0, // wait for locks forever, so that a deadlock isn't hidden by the lock timeout
        0L,
        () => (),
        configFile = testProjectDir / "deder.pkl",
        internals = noopInternals
      )
    }
    val moduleIds = Seq("common", "frontend", "backend", "uber")
    val requestsCount = 2000
    val finished = java.util.concurrent.atomic.AtomicInteger(0)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(16)
    try {
      (1 to requestsCount).foreach { _ =>
        pool.submit(() =>
          ProjectContext.run(activeProjectContext) {
            val modules = Random.shuffle(moduleIds).take(1 + Random.nextInt(moduleIds.size))
            val taskName = if Random.nextBoolean() then "task1" else "task2"
            val logger = new ServerNotificationsLogger(_ => ())
            val requestId = UUID.randomUUID().toString
            state.executeTasks(requestId, CallerType.Cli, modules, taskName, Seq.empty, false, logger, false)
            finished.incrementAndGet()
          }
        )
      }
      pool.shutdown()
      pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(finished.get(), requestsCount, "requests that finished")
    } finally pool.shutdownNow()
  }

  test("executeTask should timeout when lock is held longer than taskLockTimeoutSeconds") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    val slowTask = TaskBuilder
      .make[String](name = "slowTask", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.compileTask)
      .build { _ =>
        Thread.sleep(5000)
        ""
      }
    tasksRegistry.add(slowTask)

    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
      coreTasks,
      publishTasks,
      scalaJsTasks,
      scalaNativeTasks,
      tasksRegistry,
      Int.MaxValue,
      2,
      0L,
      () => (),
      configFile = testProjectDir / "deder.pkl",
      internals = noopInternals
      )
    }
    val serverNotificationsLogger = new ServerNotificationsLogger(_ => ())

    val requestId1 = UUID.randomUUID().toString
    val requestId2 = UUID.randomUUID().toString

    val backgroundExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    val backgroundFuture = backgroundExecutor.submit(() =>
      ProjectContext.run(activeProjectContext) {
        try {
          state.executeTasks(
            requestId1,
            CallerType.Cli,
            Seq("common"),
            "slowTask",
            Seq.empty,
            false,
            serverNotificationsLogger,
            false
          )
        } catch {
          case _: Exception =>
        }
      }
    )

    Thread.sleep(500)

    val ex = intercept[TaskEvaluationException] {
      ProjectContext.run(activeProjectContext) {
        state.executeTasks(
          requestId2,
          CallerType.Cli,
          Seq("common"),
          "slowTask",
          Seq.empty,
          false,
          serverNotificationsLogger,
          false
        )
      }
    }

    assert(
      ex.getCause.isInstanceOf[TaskLockTimeoutException],
      s"Expected TaskLockTimeoutException, got: ${ex.getCause.getClass.getName}"
    )
    assert(
      ex.getCause.getMessage.contains("Timed out waiting for lock"),
      s"Unexpected message: ${ex.getCause.getMessage}"
    )

    backgroundExecutor.shutdown()
  }

  test("executeTask with taskLockTimeoutSeconds=0 should not timeout (unlimited wait)") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    val slowTask = TaskBuilder
      .make[String](name = "slowTaskZero", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.compileTask)
      .build { _ =>
        Thread.sleep(1000)
        ""
      }
    tasksRegistry.add(slowTask)

    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
      coreTasks,
      publishTasks,
      scalaJsTasks,
      scalaNativeTasks,
      tasksRegistry,
      Int.MaxValue,
      0,
      0L,
      () => (),
      configFile = testProjectDir / "deder.pkl",
      internals = noopInternals
      )
    }
    val serverNotificationsLogger = new ServerNotificationsLogger(_ => ())

    val requestId1 = UUID.randomUUID().toString
    val requestId2 = UUID.randomUUID().toString

    val backgroundExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    val lockAcquiredLatch = new java.util.concurrent.CountDownLatch(1)
    val backgroundFuture = backgroundExecutor.submit(() =>
      ProjectContext.run(activeProjectContext) {
        try {
          lockAcquiredLatch.countDown()
          state.executeTasks(
            requestId1,
            CallerType.Cli,
            Seq("common"),
            "slowTaskZero",
            Seq.empty,
            false,
            serverNotificationsLogger,
            false
          )
        } catch {
          case _: Exception =>
        }
      }
    )

    lockAcquiredLatch.await()

    ProjectContext.run(activeProjectContext) {
      state.executeTasks(
        requestId2,
        CallerType.Cli,
        Seq("common"),
        "slowTaskZero",
        Seq.empty,
        false,
        serverNotificationsLogger,
        false
      )
    }

    backgroundExecutor.shutdown()
  }

  test("a request that waits for a lock can be cancelled, and doesn't run its tasks") {
    val tasksRegistry = TasksRegistry(coreTasks.all)
    val started = java.util.concurrent.CountDownLatch(1)
    val finish = java.util.concurrent.CountDownLatch(1)
    val runs = java.util.concurrent.atomic.AtomicInteger(0)
    val slowTask = TaskBuilder
      .make[String](name = "slowTask", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        runs.incrementAndGet()
        started.countDown()
        finish.await()
        ""
      }
    tasksRegistry.add(slowTask)
    val state = ProjectContext.run(activeProjectContext) {
      DederProjectState(
        coreTasks,
        publishTasks,
        scalaJsTasks,
        scalaNativeTasks,
        tasksRegistry,
        Int.MaxValue,
        0,
        0L,
        () => (),
        configFile = testProjectDir / "deder.pkl",
        internals = noopInternals
      )
    }
    val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
    def submit(requestId: String) = pool.submit(() =>
      ProjectContext.run(activeProjectContext) {
        val logger = new ServerNotificationsLogger(_ => ())
        state.executeTasks(requestId, CallerType.Cli, Seq("common"), "slowTask", Seq.empty, false, logger, false)
      }
    )
    try {
      val holder = submit("holder")
      started.await()
      val waiting = submit("waiting")
      while !DederGlobals.cancellationTokens.containsKey("waiting") do Thread.sleep(10)
      Thread.sleep(200) // let it reach the lock
      state.cancelRequest("waiting")
      val error = intercept[java.util.concurrent.ExecutionException] {
        waiting.get(5, java.util.concurrent.TimeUnit.SECONDS)
      }
      assert(error.getCause.getMessage.contains("was cancelled"), error.getCause.getMessage)
      assert(!DederGlobals.cancellationTokens.containsKey("waiting"))
      finish.countDown()
      holder.get(10, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(runs.get(), 1)
      submit("next").get(10, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(runs.get(), 2, "the locks must be free again")
    } finally {
      finish.countDown()
      pool.shutdownNow()
    }
  }
}
