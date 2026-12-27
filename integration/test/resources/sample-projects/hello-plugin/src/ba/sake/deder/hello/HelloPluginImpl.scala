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

    Right(PluginSetup(Seq(helloTask, helloConfigTask, cachedHelloTask, generatedResourceTask)))
  }
}
