package ba.sake.deder.hello

import ba.sake.deder.plugin.*

class HelloPluginImpl extends DederPlugin {
  def id: String = "hello"

  override def init(ctx: PluginContext): Either[String, PluginSetup] = {
    val pluginModule = ctx.evaluateConfig("HelloPluginModule.pkl", classOf[HelloPluginModule])
    val greeting = pluginModule.config.greeting

    val helloTask = TaskBuilder[String]("hello")
      .build { taskCtx =>
        taskCtx.log.info(greeting)
        greeting
      }

    val helloConfigTask = TaskBuilder
      .configValue[String]("helloConfig")
      .build(_ => greeting)

    val cachedHelloTask = TaskBuilder[String]("cachedHello")
      .dependsOn(helloConfigTask)
      .buildCached { taskCtx =>
        val Tuple1(configuredGreeting) = taskCtx.depResults
        s"Cached: $configuredGreeting"
      }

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
        val (scalaVersion, sources, classpath, originalClasses) = taskCtx.depResults
        val copies = sources.map { source =>
          val copy = taskCtx.out / "sources" / source.last
          os.write.over(copy, os.read(source) + taskCtx.args.mkString("\n", "\n", "\n"), createFolders = true)
          copy
        }
        val classesDir = taskCtx.out / "classes"
        val request = CompileRequest(scalaVersion, copies, classpath.filterNot(_ == originalClasses), classesDir)
        val result = taskCtx.compile(request)
        val classFiles = os.walk(classesDir).filter(_.ext == "class").map(_.last).sorted
        val errors = result.errors.map(e => s"${e.file.map(_.last).mkString}:${e.line.mkString}")
        s"errors=${errors.mkString(",")} classes=${classFiles.mkString(",")}"
      }

    Right(PluginSetup(Seq(helloTask, helloConfigTask, cachedHelloTask, generatedResourceTask, compileCopyTask)))
  }
}
