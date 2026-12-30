package ba.sake.deder.scalajs

import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.config.DederProject.{ModuleType, ScalaJsModule, ScalaJsModuleKind, ScalaJsTestModule}
import ba.sake.deder.testing.{DederTestResults, FailedTests, JUnitXmlReportWriter, NoTestsFound, TestResultsSummary}
import ba.sake.deder.*
import ba.sake.deder.core.*

class ScalaJsTasks(coreTasks: CoreTasks) {

  private val moduleKindTask = ConfigValueTask[String](
    name = "moduleKind",
    supportedModuleTypes = Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST),
    internal = true,
    execute = ctx => ctx.module.asInstanceOf[ScalaJsModule].moduleKind.name()
  )

  private val linkerConfigTask = ConfigValueTask[ScalaJsLinkerSettings](
    name = "linkerConfig",
    supportedModuleTypes = Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST),
    internal = true,
    execute = ctx => ScalaJsLinkerSettings.fromConfig(ctx.module.asInstanceOf[ScalaJsModule].linkerConfig)
  )

  val fastLinkJsTask = CachedTaskBuilder
    .make[DederPath](
      name = "fastLinkJs",
      supportedModuleTypes = Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST),
      category = "Scala.js"
    )
    .withDescription("Link Scala.js output with fast-development settings")
    // v1: result is a project-relative DederPath (was an absolute path String)
    .withCacheVersion(1)
    .dependsOn(coreTasks.runClasspathTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .dependsOn(moduleKindTask)
    .dependsOn(linkerConfigTask)
    .build { ctx =>
      val (classpath, mainClass, moduleKind, linkerConfig) = ctx.depResults
      val irContainers = classpath
      os.makeDir.all(ctx.out)
      val worker = ScalaJsWorkerLoader.load(
        ctx.module.asInstanceOf[ScalaJsModule].scalaJsVersion,
        ctx.dependencyResolver,
        ctx.notifications
      )
      val linker = new ScalaJsLinker(worker, ctx.notifications, ctx.module.id)
      linker.linkFast(
        irContainers = irContainers,
        outputDir = ctx.out,
        testModule = ctx.module.isInstanceOf[ScalaJsTestModule],
        mainClass = mainClass,
        jsModuleKind = ScalaJsModuleKind.valueOf(moduleKind),
        linkerConfig = linkerConfig
      )
      DederPath(ctx.out)
    }

  val fullLinkJsTask = CachedTaskBuilder
    .make[DederPath](
      name = "fullLinkJs",
      supportedModuleTypes = Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST),
      category = "Scala.js"
    )
    .withDescription("Link a fully optimized Scala.js bundle")
    // v1: result is a project-relative DederPath (was an absolute path String)
    .withCacheVersion(1)
    .dependsOn(coreTasks.runClasspathTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .dependsOn(moduleKindTask)
    .dependsOn(linkerConfigTask)
    .build { ctx =>
      val (classpath, mainClass, moduleKind, linkerConfig) = ctx.depResults
      os.makeDir.all(ctx.out)
      val worker = ScalaJsWorkerLoader.load(
        ctx.module.asInstanceOf[ScalaJsModule].scalaJsVersion,
        ctx.dependencyResolver,
        ctx.notifications
      )
      val linker = new ScalaJsLinker(worker, ctx.notifications, ctx.module.id)
      linker.linkFull(
        irContainers = classpath,
        outputDir = ctx.out,
        testModule = ctx.module.isInstanceOf[ScalaJsTestModule],
        mainClass = mainClass,
        jsModuleKind = ScalaJsModuleKind.valueOf(moduleKind),
        linkerConfig = linkerConfig
      )
      DederPath(ctx.out)
    }

  val linkJsTask = CachedTaskBuilder
    .make[DederPath](
      name = "linkJs",
      supportedModuleTypes = Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST),
      category = "Scala.js"
    )
    .withDescription("Link Scala.js output using configured linker settings")
    // v1: result is a project-relative DederPath (was an absolute path String)
    .withCacheVersion(1)
    .dependsOn(coreTasks.runClasspathTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .dependsOn(moduleKindTask)
    .dependsOn(linkerConfigTask)
    .build { ctx =>
      val (classpath, mainClass, moduleKind, linkerConfig) = ctx.depResults
      val irContainers = classpath
      os.makeDir.all(ctx.out)
      val worker = ScalaJsWorkerLoader.load(
        ctx.module.asInstanceOf[ScalaJsModule].scalaJsVersion,
        ctx.dependencyResolver,
        ctx.notifications
      )
      val linker = new ScalaJsLinker(worker, ctx.notifications, ctx.module.id)
      linker.link(
        irContainers = irContainers,
        outputDir = ctx.out,
        testModule = ctx.module.isInstanceOf[ScalaJsTestModule],
        mainClass = mainClass,
        jsModuleKind = ScalaJsModuleKind.valueOf(moduleKind),
        linkerConfig = linkerConfig
      )
      DederPath(ctx.out)
    }

  val runJsTask = TaskBuilder
    .make[Seq[String]](
      name = "runJs",
      singleton = true,
      supportedModuleTypes = Set(ModuleType.SCALA_JS),
      category = "Scala.js"
    )
    .withDescription("Run the linked Scala.js module with Node.js")
    .dependsOn(fastLinkJsTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .build { ctx =>
      val (linkedJsDir, finalMainClass) = ctx.depResults
      finalMainClass match {
        case Some(mc) =>
          val linkedJsPath = linkedJsDir.absPath / "main.js"
          val cmd = Seq("node", "--enable-source-maps", linkedJsPath.toString) ++ ctx.args
          ctx.notifications.add(ServerNotification.RunSubprocess(cmd, Map.empty, ctx.watch))
          cmd
        case None =>
          throw DederException(s"No main class specified for Scala.js module: ${ctx.module.id}. " +
            "Please add a 'mainClass' to the module in deder.pkl, or ensure exactly one @main method is defined.")
      }
    }

  val testJsTask = TaskBuilder
    .make[DederTestResults](
      name = "test",
      supportedModuleTypes = Set(ModuleType.SCALA_JS_TEST),
      category = "Scala.js"
    )
    .withDescription("Run Scala.js tests")
    .dependsOn(fastLinkJsTask)
    .dependsOn(coreTasks.testClassesTask)
    .buildSummarized[TestResultsSummary](
      execute = { ctx =>
        val (linkedJsDir, discoveredTests) = ctx.depResults
        OutputCaptureContext.withCapture(ctx.notifications, ctx.module.id) {
          val jsModule = ctx.module.asInstanceOf[ScalaJsTestModule]
          val worker = ScalaJsWorkerLoader.load(jsModule.scalaJsVersion, ctx.dependencyResolver, ctx.notifications)
          val runner = new ScalaJsTestRunner(worker, ctx.notifications, ctx.module.id)
          val allResults = FailedTests.run(ctx.args, ctx.out, ctx.notifications, ctx.module.id) { testOptions =>
            val results = runner.run(
              discoveredTests = discoveredTests,
              linkedJsDir = linkedJsDir.absPath,
              moduleKind = jsModule.moduleKind,
              testOptions = testOptions,
              testParallelism = { val n = jsModule.testParallelism.toInt; if n == 0 then Runtime.getRuntime.availableProcessors() else n }
            )
            JUnitXmlReportWriter.outputDir(ctx.module, ctx.out).foreach(JUnitXmlReportWriter.writeReports(results, _))
            results
          }
          NoTestsFound.mark(allResults, discoveredTests, ctx.args, DederGlobals.classesDir(ctx.module.id))
        }
      },
      isResultSuccessful = _.success
    )

  val all: Seq[Task[?, ?, ?]] = Seq(
    moduleKindTask,
    linkerConfigTask,
    fastLinkJsTask,
    fullLinkJsTask,
    linkJsTask,
    runJsTask,
    testJsTask
  )
}
