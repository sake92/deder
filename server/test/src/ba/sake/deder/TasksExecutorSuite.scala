package ba.sake.deder

import java.util.concurrent.atomic.AtomicBoolean
import scala.collection.immutable.AbstractSeq
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.deps.DependencyResolver

class TasksExecutorSuite extends munit.FunSuite {

  private val projectRoot = os.pwd / "server/test/resources/sample-projects/simple"
  private val projectConfig =
    ConfigParser(writeJson = false)
      .parse(projectRoot / "deder.pkl")
      .getOrElse(fail("Failed to parse simple test project configuration"))
  private val coreTasks = CoreTasks()

  override def beforeEach(context: BeforeEach): Unit =
    super.beforeEach(context)

  private def inProjectContext[T](body: => T): T =
    ProjectContext.run(ProjectContext(projectRoot))(body)

  private def newExecutor(
      extraTasks: Seq[Task[?, ?, ?]] = Seq.empty,
      projectConfig: ba.sake.deder.config.DederProject = projectConfig
  ): TasksExecutor = {
    val tasksResolver = TasksResolver(projectConfig, TasksRegistry(coreTasks.all ++ extraTasks))
    val sdk = OpenTelemetrySdk
      .builder()
      .setMeterProvider(SdkMeterProvider.builder().build())
      .build()
    val internals = DederProjectInternalsImpl(sdk.getMeter("test"), CacheStatsRegistry())
    val repositories = DependencyResolver.assembleRepositories(Seq.empty, includeDefaultRepos = true)
    val dependencyResolver = DependencyResolver(repositories, CacheStatsRegistry())
    TasksExecutor(
      projectConfig,
      tasksResolver.modulesGraph,
      tasksResolver.taskInstancesGraph,
      dependencyResolver,
      internals
    )
  }

  private def taskInstance(
      taskName: String,
      extraTasks: Seq[Task[?, ?, ?]],
      moduleId: String = "core",
      projectConfig: ba.sake.deder.config.DederProject = projectConfig
  ): TaskInstance = {
    val tasksResolver = TasksResolver(projectConfig, TasksRegistry(coreTasks.all ++ extraTasks))
    tasksResolver
      .taskInstancesPerModule(moduleId)
      .find(_.task.name == taskName)
      .getOrElse(fail(s"Task '$taskName' not found on module '$moduleId'"))
  }

  test("task preparation failures become task failures and do not execute the body") {
    var executed = false
    val prepFailure = TaskBuilder
      .make[String]("prepFailure", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.scalaVersionTask)
      .build { _ =>
        executed = true
        "unexpected"
      }
    val ti = taskInstance(prepFailure.name, Seq(prepFailure))

    val results = inProjectContext {
      newExecutor(Seq(prepFailure)).execute(
        requestId = "prep-failure",
        stages = Seq(Seq(ti)),
        moduleIds = Seq("core"),
        taskName = prepFailure.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    val failure = results
      .collectFirst { case f: TaskExecResult.Failure => f }
      .getOrElse(fail(s"Expected a failure result, got $results"))
    assertEquals(failure.taskInstance.id, ti.id)
    assert(failure.error.contains("core.scalaVersion"), s"Unexpected preparation error: ${failure.error}")
    assert(!executed, "Task body should not run when dependency preparation fails")
  }

  test("unexpected stage failures are rethrown to the request boundary") {
    val executor = newExecutor()
    val explodingStage = new AbstractSeq[TaskInstance] {
      override def apply(index: Int): TaskInstance =
        throw new AssertionError(s"unexpected stage access: $index")

      override def iterator: Iterator[TaskInstance] =
        throw RuntimeException("stage failure")

      override def length: Int = 0
    }

    val error = intercept[RuntimeException] {
      inProjectContext {
        executor.execute(
          requestId = "stage-failure",
          stages = Seq(explodingStage),
          moduleIds = Seq("core"),
          taskName = "compile",
          args = Seq.empty,
          watch = false,
          serverNotificationsLogger = ServerNotificationsLogger(_ => ())
        ).results
      }
    }
    assertEquals(error.getMessage, "stage failure")
  }

  test("ordinary task failures remain failure outcomes") {
    val ordinaryFailure = TaskBuilder
      .make[String]("ordinaryFailure", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ => throw RuntimeException("ordinary failure") }
    val ti = taskInstance(ordinaryFailure.name, Seq(ordinaryFailure))

    val results = inProjectContext {
      newExecutor(Seq(ordinaryFailure)).execute(
        requestId = "ordinary-failure",
        stages = Seq(Seq(ti)),
        moduleIds = Seq("core"),
        taskName = ordinaryFailure.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    assertEquals(results.collect { case f: TaskExecResult.Failure => f }.map(_.error), Seq("ordinary failure"))
  }

  test("a failure in one module does not abort independent modules in the same stage") {
    var successfulModuleExecuted = false
    val mixedOutcome = TaskBuilder
      .make[String]("mixedOutcome", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { ctx =>
        if ctx.module.id == "core" then throw RuntimeException("core failure")
        successfulModuleExecuted = true
        "app success"
      }
    val taskInstances = Seq(
      taskInstance(mixedOutcome.name, Seq(mixedOutcome), moduleId = "core"),
      taskInstance(mixedOutcome.name, Seq(mixedOutcome), moduleId = "app")
    )

    val results = inProjectContext {
      newExecutor(Seq(mixedOutcome)).execute(
        requestId = "independent-modules",
        stages = Seq(taskInstances),
        moduleIds = Seq("core", "app"),
        taskName = mixedOutcome.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    assertEquals(results.collect { case f: TaskExecResult.Failure => f }.map(_.taskInstance.moduleId), Seq("core"))
    assertEquals(results.collect { case s: TaskExecResult.Success => s }.map(_.taskInstance.moduleId), Seq("app"))
    assert(successfulModuleExecuted, "Independent module should execute even when another module fails")
  }

  test("cancellation after task execution remains a cancelled outcome") {
    val cancelledTask = TaskBuilder
      .make[String]("cancelledTask", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        DederGlobals.cancellationTokens.get("cancelled-task").set(true)
        "completed"
      }
    val ti = taskInstance(cancelledTask.name, Seq(cancelledTask))
    val requestId = "cancelled-task"
    DederGlobals.cancellationTokens.put(requestId, new AtomicBoolean(false))

    try {
      val results = inProjectContext {
        newExecutor(Seq(cancelledTask)).execute(
          requestId = requestId,
          stages = Seq(Seq(ti)),
          moduleIds = Seq("core"),
          taskName = cancelledTask.name,
          args = Seq.empty,
          watch = false,
          serverNotificationsLogger = ServerNotificationsLogger(_ => ())
        ).results
      }

      val cancelled = results
        .collectFirst { case c: TaskExecResult.Cancelled => c }
        .getOrElse(fail(s"Expected a cancellation result, got $results"))
      assertEquals(cancelled.taskInstance.id, ti.id)
      assert(cancelled.message.contains("cancelled"), s"Unexpected cancellation message: ${cancelled.message}")
    } finally {
      DederGlobals.cancellationTokens.remove(requestId)
    }
  }

  test("tasks that don't depend on a cancelled task are not started after cancellation") {
    val requestId = "cancelled-independent"
    var independentExecuted = false
    val cancelling = TaskBuilder
      .make[String]("cancelling", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        DederGlobals.cancellationTokens.get(requestId).set(true)
        "completed"
      }
    val independent = TaskBuilder
      .make[String]("independent", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        independentExecuted = true
        "unexpected"
      }
    val extraTasks = Seq(cancelling, independent)
    DederGlobals.cancellationTokens.put(requestId, new AtomicBoolean(false))

    try {
      val results = inProjectContext {
        newExecutor(extraTasks).execute(
          requestId = requestId,
          stages = Seq(
            Seq(taskInstance(cancelling.name, extraTasks)),
            Seq(taskInstance(independent.name, extraTasks))
          ),
          moduleIds = Seq("core"),
          taskName = independent.name,
          args = Seq.empty,
          watch = false,
          serverNotificationsLogger = ServerNotificationsLogger(_ => ())
        ).results
      }

      assertEquals(results.collect { case c: TaskExecResult.Cancelled => c.taskInstance.id }, Seq("core.independent"))
      assert(!independentExecuted, "Task should not start after the request is cancelled")
    } finally {
      DederGlobals.cancellationTokens.remove(requestId)
    }
  }

  // "app" depends on "core"
  private lazy val dependentConfig = {
    val configPath = (os.pwd / "config/resources/ba/sake/deder/config/DederProject.pkl").toNIO.toUri.toString
    ConfigParser(writeJson = false)
      .parse(
        org.pkl.core.ModuleSource.text(
          s"""amends "$configPath"
             |local const core: ScalaModule = new { id = "core"; scalaVersion = "3.0.0" }
             |modules {
             |  core
             |  new ScalaModule { id = "app"; scalaVersion = "3.0.0"; moduleDeps { core } }
             |}
             |""".stripMargin
        )
      )
      .fold(err => fail(err), identity)
  }

  private val coreRootFail = TaskBuilder
    .make[String]("rootFail", supportedModuleTypes = Set(ModuleType.SCALA))
    .build { ctx => if ctx.module.id == "core" then throw RuntimeException("boom details") else "ok" }

  test("tasks that depend on a failed task, also through a skipped one, are skipped with the root failure") {
    val target = TaskBuilder
      .make[String]("target", transitive = true, supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreRootFail)
      .build { _ => "never" }
    val extraTasks = Seq(coreRootFail, target)
    def instance(task: String, module: String) = taskInstance(task, extraTasks, module, dependentConfig)

    val results = inProjectContext {
      newExecutor(extraTasks, dependentConfig).execute(
        requestId = "dependent-skip",
        stages = Seq(
          Seq(instance(coreRootFail.name, "app"), instance(coreRootFail.name, "core")),
          Seq(instance(target.name, "core")),
          Seq(instance(target.name, "app"))
        ),
        moduleIds = Seq("core", "app"),
        taskName = target.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    val skipped = results.collect { case s: TaskExecResult.Skipped => s }
    assertEquals(skipped.map(_.taskInstance.id), Seq("core.target", "app.target"))
    assertEquals(skipped.map(_.because.taskInstance.id).distinct, Seq("core.rootFail"))
    assertEquals(skipped.map(_.because.error).distinct, Seq("boom details"))
  }

  test("tasks that don't depend on a failed task run, in the same module and in dependent modules") {
    val independent = TaskBuilder
      .make[String]("independent", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { ctx => ctx.module.id }
    val extraTasks = Seq(coreRootFail, independent)
    def instance(task: String, module: String) = taskInstance(task, extraTasks, module, dependentConfig)

    val results = inProjectContext {
      newExecutor(extraTasks, dependentConfig).execute(
        requestId = "independent-run",
        stages = Seq(
          Seq(instance(coreRootFail.name, "core")),
          Seq(instance(independent.name, "core"), instance(independent.name, "app"))
        ),
        moduleIds = Seq("core", "app"),
        taskName = independent.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    assertEquals(results.collect { case s: TaskExecResult.Success => s.value }, Seq[Any]("core", "app"))
    assertEquals(results.size, 2)
  }

  test("durations cover each target task, not the tasks it depends on") {
    val slowDep = TaskBuilder
      .make[String]("slowDep", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        Thread.sleep(300)
        "dep"
      }
    val target = TaskBuilder
      .make[String]("timedTarget", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(slowDep)
      .build { _ =>
        Thread.sleep(20)
        "target"
      }
    val extraTasks = Seq(slowDep, target)
    val depTi = taskInstance(slowDep.name, extraTasks)
    val targetTi = taskInstance(target.name, extraTasks)

    val execution = inProjectContext {
      newExecutor(extraTasks).execute(
        requestId = "durations",
        stages = Seq(Seq(depTi), Seq(targetTi)),
        moduleIds = Seq("core"),
        taskName = target.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      )
    }

    assertEquals(execution.durations.keySet, Set(targetTi.id))
    val targetMillis = execution.durations(targetTi.id).toMillis
    assert(targetMillis >= 20 && targetMillis < 300, s"target took ${targetMillis}ms, should exclude slowDep's 300ms")
  }
}
