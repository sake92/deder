package ba.sake.deder.hello

import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.plugin.*

class HelloPluginImpl extends DederPlugin {
  def id: String = "hello"

  override def init(ctx: PluginContext): Either[String, PluginSetup] = {
    val pluginModule = ctx.evaluateConfig(classOf[HelloPluginModule])
    val greeting = pluginModule.config.greeting

    val helloTask = TaskBuilder[String]("hello")
      .build { taskCtx =>
        taskCtx.log.info(greeting)
        greeting
      }

    val helloConfigTask = TaskBuilder
      .configValue[String]("helloConfig")
      .build { _ =>
        if greeting.isEmpty then throw RuntimeException("greeting must not be empty")
        greeting
      }

    val cachedHelloTask = TaskBuilder[String]("cachedHello")
      .dependsOn(helloConfigTask)
      .buildCached { taskCtx =>
        val Tuple1(configuredGreeting) = taskCtx.depResults
        s"Cached: $configuredGreeting"
      }

    val helloFilesTask = TaskBuilder
      .sourceFiles("helloFiles")
      .build { taskCtx =>
        val file = taskCtx.projectRoot / "hello.txt"
        if !os.exists(file) then throw RuntimeException("hello.txt does not exist")
        Seq(file)
      }

    val helloFromFileTask = TaskBuilder[String]("helloFromFile")
      .dependsOn(helloFilesTask)
      .build(taskCtx => s"From file: ${os.read(taskCtx.depResults._1.head)}")

    val helloDirFilesTask = TaskBuilder
      .sourceFiles("helloDirFiles")
      .build { taskCtx =>
        val dir = taskCtx.projectRoot / "hello-dir"
        if os.exists(dir) then os.list(dir).filter(os.isFile).sorted else Seq.empty
      }

    val helloFromDirTask = TaskBuilder[String]("helloFromDir")
      .dependsOn(helloDirFilesTask)
      .build(taskCtx => s"From dir: [${taskCtx.depResults._1.map(_.last).mkString(",")}]")

    val generatedResourceTask = TaskBuilder
      .resourceGenerator("generatedResource")
      .build { taskCtx =>
        val content = os.read(taskCtx.projectRoot / "generated-resource.txt")
        val output = taskCtx.out / "plugin-generated-resource.txt"
        os.write.over(output, content, createFolders = true)
        taskCtx.out
      }

    // compiles a changed copy of the module's sources with Deder's compiler
    val compileCopyTask = TaskBuilder[String]("compileCopy")
      .dependsOn(ctx.coreTasks.scalaVersion)
      .dependsOn(ctx.coreTasks.sourceFiles)
      .dependsOn(ctx.coreTasks.compileClasspath)
      .dependsOn(ctx.coreTasks.compile)
      .build { taskCtx =>
        val (scalaVersion, sources, classpath, original) = taskCtx.depResults
        val copies = sources.map { source =>
          val copy = taskCtx.out / "sources" / source.last
          os.write.over(copy, os.read(source) + taskCtx.args.mkString("\n", "\n", "\n"), createFolders = true)
          copy
        }
        val classesDir = taskCtx.out / "classes"
        val request = CompileRequest(scalaVersion, copies, classpath.filterNot(_ == original.classesDir), classesDir)
        val result = taskCtx.compile(request)
        val classFiles = os.walk(classesDir).filter(_.ext == "class").map(_.last).sorted
        val errors = result.errors.map(e => s"${e.file.map(_.last).mkString}:${e.line.mkString}")
        s"errors=${errors.mkString(",")} classes=${classFiles.mkString(",")}"
      }

    // uses the other requests of TaskContext: tests, dependencies and a subprocess
    val requestsTask = TaskBuilder[String]("requests")
      .withSupportedModuleTypes(Set(ModuleType.SCALA_TEST))
      .dependsOn(ctx.coreTasks.testClasses)
      .dependsOn(ctx.coreTasks.runClasspath)
      .dependsOn(ctx.coreTasks.compile)
      .build { taskCtx =>
        val (tests, classpath, compiled) = taskCtx.depResults
        val testRequest = TestRequest(tests, classpath)
          .withArgs(taskCtx.args)
          .withExtraJvmOptions(Seq("-Dhello.option=from-plugin"))
        val results = taskCtx.runTests(testRequest)
        val jars = taskCtx.fetchDependencies(FetchRequest(Seq(Dependency("org.jsoup:jsoup:1.21.1", "3.7.4"))))
        val warnings = compiled.warnings.map(w => s"${w.file.map(_.last).mkString}:${w.line.mkString}:${w.column.mkString}")
        val summary = s"passed=${results.passed} failed=${results.failed} jars=${jars.map(_.last).mkString(",")} " +
          s"warnings=${warnings.mkString(",")}"
        taskCtx.log.info(summary)
        val java = os.Path(sys.props("java.home")) / "bin" / "java"
        // last: the client exits with the subprocess, and shows nothing sent after it
        taskCtx.runSubprocess(
          SubprocessRequest(Seq(java.toString, "-version")).withEnvVars(Map("JDK_JAVA_OPTIONS" -> "-Dhello.env=set"))
        )
        summary
      }

    Right(
      PluginSetup(
        Seq(
          helloTask,
          helloConfigTask,
          cachedHelloTask,
          helloFilesTask,
          helloFromFileTask,
          helloDirFilesTask,
          helloFromDirTask,
          generatedResourceTask,
          compileCopyTask,
          requestsTask
        )
      )
    )
  }
}
