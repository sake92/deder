package ba.sake.deder.examples.plugins

import ba.sake.deder.plugin.*

class HelloPluginImpl extends DederPlugin {
  def id: String = "hello"

  override def init(ctx: PluginContext): Either[String, PluginSetup] = {
    // test if classpath isolation works,
    // os.BasicStatInfo exists in os-lib 0.3.0, removed in later versions
    println(os.BasicStatInfo)

    val pluginModule = ctx.evaluateConfig("HelloPlugin.pkl", classOf[Hello])
    val greeting = pluginModule.config.greeting

    val helloTask = TaskBuilder[String]("hello")
      .dependsOn(ctx.coreTasks.compile)
      .build { taskCtx =>
        taskCtx.log.info(greeting)
        "done"
      }

    Right(PluginSetup(Seq(helloTask)))
  }
}
