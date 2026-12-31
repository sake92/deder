package ba.sake.deder

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.deps.DependencyResolver

class TasksExecutorSuite extends munit.FunSuite {

  private val projectRoot = RepoRoot.path / "server/test/resources/sample-projects/simple"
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
      projectConfig: ba.sake.deder.config.DederProject = projectConfig,
      onTaskFinished: (TaskInstance, Option[Throwable]) => Unit = (_, _) => ()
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
      internals,
      onTaskFinished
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
        taskInstances = Seq(ti),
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

  test("fatal errors are rethrown to the request boundary, without waiting for other tasks") {
    val fatal = TaskBuilder
      .make[String]("fatal", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { ctx =>
        if ctx.module.id == "core" then throw NoClassDefFoundError("missing/PluginClass")
        Thread.sleep(60_000)
        "unexpected"
      }

    // not `intercept`: munit aborts the whole suite on a LinkageError
    val rethrown =
      try {
        inProjectContext {
          newExecutor(Seq(fatal)).execute(
            requestId = "fatal-error",
            taskInstances = Seq(taskInstance(fatal.name, Seq(fatal)), taskInstance(fatal.name, Seq(fatal), "app")),
            moduleIds = Seq("core", "app"),
            taskName = fatal.name,
            args = Seq.empty,
            watch = false,
            serverNotificationsLogger = ServerNotificationsLogger(_ => ())
          )
        }
        None
      } catch { case e: NoClassDefFoundError => Some(e.getMessage) }
    assertEquals(rethrown, Some("missing/PluginClass"))
  }

  test("a task starts as soon as its own dependencies are done, results keep the planned order") {
    // core.first can only finish after app.second started, although app.second is "deeper" in the plan
    val appSecondStarted = CountDownLatch(1)
    val first = TaskBuilder
      .make[String]("first", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { ctx =>
        if ctx.module.id == "core" && !appSecondStarted.await(20, TimeUnit.SECONDS) then
          throw RuntimeException("app.second waited for core.first")
        s"${ctx.module.id} first"
      }
    val second = TaskBuilder
      .make[String]("second", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(first)
      .build { ctx =>
        if ctx.module.id == "app" then appSecondStarted.countDown()
        s"${ctx.depResults._1}, second"
      }
    val extraTasks = Seq(first, second)

    val results = inProjectContext {
      newExecutor(extraTasks).execute(
        requestId = "no-stages",
        taskInstances = Seq(
          taskInstance(first.name, extraTasks, "core"),
          taskInstance(first.name, extraTasks, "app"),
          taskInstance(second.name, extraTasks, "core"),
          taskInstance(second.name, extraTasks, "app")
        ),
        moduleIds = Seq("core", "app"),
        taskName = second.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    assertEquals(
      results.collect { case s: TaskExecResult.Success => s.value },
      Seq[Any]("core first, second", "app first, second")
    )
  }

  test("ordinary task failures remain failure outcomes") {
    val ordinaryFailure = TaskBuilder
      .make[String]("ordinaryFailure", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ => throw RuntimeException("ordinary failure") }
    val ti = taskInstance(ordinaryFailure.name, Seq(ordinaryFailure))

    val results = inProjectContext {
      newExecutor(Seq(ordinaryFailure)).execute(
        requestId = "ordinary-failure",
        taskInstances = Seq(ti),
        moduleIds = Seq("core"),
        taskName = ordinaryFailure.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }

    assertEquals(results.collect { case f: TaskExecResult.Failure => f }.map(_.error), Seq("ordinary failure"))
  }

  test("a failure in one module does not abort independent modules") {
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
        taskInstances = taskInstances,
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
          taskInstances = Seq(ti),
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

  test("a task that finishes while a cancellation interrupts it is a cancelled outcome") {
    val requestId = "cancelled-interrupted"
    val interrupted = TaskBuilder
      .make[String]("interrupted", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ =>
        DederGlobals.cancellationTokens.get(requestId).set(true)
        Thread.currentThread().interrupt() // the task never notices it, e.g. it only computes
        "completed"
      }
    DederGlobals.cancellationTokens.put(requestId, new AtomicBoolean(false))

    try {
      val results = inProjectContext {
        newExecutor(Seq(interrupted)).execute(
          requestId = requestId,
          taskInstances = Seq(taskInstance(interrupted.name, Seq(interrupted))),
          moduleIds = Seq("core"),
          taskName = interrupted.name,
          args = Seq.empty,
          watch = false,
          serverNotificationsLogger = ServerNotificationsLogger(_ => ())
        ).results
      }
      assertEquals(results.collect { case c: TaskExecResult.Cancelled => c.taskInstance.id }, Seq("core.interrupted"))
    } finally {
      DederGlobals.cancellationTokens.remove(requestId)
    }
  }

  test("no task is started after the request is cancelled, even if its dependencies succeeded") {
    val requestId = "cancelled-before-start"
    var executed = false
    val dependency = TaskBuilder
      .make[String]("dependency", supportedModuleTypes = Set(ModuleType.SCALA))
      .build { _ => "completed" }
    val target = TaskBuilder
      .make[String]("target", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(dependency)
      .build { _ =>
        executed = true
        "unexpected"
      }
    val extraTasks = Seq(dependency, target)
    DederGlobals.cancellationTokens.put(requestId, new AtomicBoolean(false))

    try {
      val results = inProjectContext {
        // cancel right after the dependency succeeded
        newExecutor(
          extraTasks,
          onTaskFinished = (_, _) => DederGlobals.cancellationTokens.get(requestId).set(true)
        ).execute(
          requestId = requestId,
          taskInstances = Seq(taskInstance(dependency.name, extraTasks), taskInstance(target.name, extraTasks)),
          moduleIds = Seq("core"),
          taskName = target.name,
          args = Seq.empty,
          watch = false,
          serverNotificationsLogger = ServerNotificationsLogger(_ => ())
        ).results
      }

      assertEquals(results.collect { case c: TaskExecResult.Cancelled => c.taskInstance.id }, Seq("core.target"))
      assert(!executed, "Task should not start after the request is cancelled")
    } finally {
      DederGlobals.cancellationTokens.remove(requestId)
    }
  }

  // "app" depends on "core"
  private lazy val dependentConfig = {
    val configPath = (RepoRoot.path / "config/resources/ba/sake/deder/config/DederProject.pkl").toNIO.toUri.toString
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
        taskInstances = Seq(
          instance(coreRootFail.name, "app"),
          instance(coreRootFail.name, "core"),
          instance(target.name, "core"),
          instance(target.name, "app")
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

  /** Runs `pipelined` and `after`, which depends on it, in "core" and in "app", which depends on "core". */
  private def runPipelined(pipelined: TaskExecContext[String, ?] => String, after: String => Unit) = {
    val pipelinedTask = CachedTaskBuilder
      .make[String]("pipelined", transitive = true, supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(coreTasks.scalaVersionTask)
      .buildSummarized[MultiModuleResults[String]](execute = pipelined, canStartEarly = Some((_, _) => true))
    val afterTask = TaskBuilder
      .make[String]("after", supportedModuleTypes = Set(ModuleType.SCALA))
      .dependsOn(pipelinedTask)
      .build { ctx =>
        after(ctx.module.id)
        ctx.depResults._1
      }
    val extraTasks = Seq(pipelinedTask, afterTask)
    val instances =
      for
        task <- Seq("scalaVersion", pipelinedTask.name, afterTask.name)
        module <- Seq("core", "app")
      yield taskInstance(task, extraTasks, module, dependentConfig)
    ProjectContext.run(ProjectContext(os.temp.dir())) {
      newExecutor(extraTasks, dependentConfig).execute(
        requestId = "pipelined",
        taskInstances = instances,
        moduleIds = Seq("core", "app"),
        taskName = afterTask.name,
        args = Seq.empty,
        watch = false,
        serverNotificationsLogger = ServerNotificationsLogger(_ => ())
      ).results
    }
  }

  test("a task starts with the early result of a dependency, but is done only after it") {
    val appDone = CountDownLatch(1)
    @volatile var coreDone = false
    @volatile var ranTooEarly = false
    val results = runPipelined(
      pipelined = ctx =>
        if ctx.module.id == "core" then {
          ctx.earlyResult("core early")
          if !appDone.await(20, TimeUnit.SECONDS) then throw RuntimeException("app waited for core")
          Thread.sleep(200) // enough for app.after to start, if it didn't wait
          coreDone = true
          "core"
        } else {
          appDone.countDown()
          s"app with ${ctx.transitiveResults.flatten.mkString}"
        },
      after = module => if module == "app" && !coreDone then ranTooEarly = true
    )
    assertEquals(results.collect { case s: TaskExecResult.Success => s.value }, Seq[Any]("core", "app with core early"))
    assert(!ranTooEarly, "app.after should wait for core.pipelined")
  }

  test("a task that started early is skipped when its dependency fails later") {
    val appDone = CountDownLatch(1)
    val results = runPipelined(
      pipelined = ctx =>
        if ctx.module.id == "core" then {
          ctx.earlyResult("core early")
          appDone.await(20, TimeUnit.SECONDS)
          throw RuntimeException("backend failed")
        } else {
          appDone.countDown()
          "app"
        },
      after = _ => fail("should not run")
    )
    val skipped = results.collect { case s: TaskExecResult.Skipped => s }
    assertEquals(skipped.map(_.taskInstance.id), Seq("core.after", "app.after"))
    assertEquals(skipped.map(_.because.error).distinct, Seq("backend failed"))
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
        taskInstances = Seq(
          instance(coreRootFail.name, "core"),
          instance(independent.name, "core"),
          instance(independent.name, "app")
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
        taskInstances = Seq(depTi, targetTi),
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
