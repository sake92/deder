package ba.sake.deder.examples.plugins

import ba.sake.deder.plugin.*

class HelloPluginImpl extends DederPlugin {
  def id: String = "hello2"

  override def init(ctx: PluginContext): Either[String, PluginSetup] = {
    // test if classpath isolation works,
    // os.zip exists from os-lib 0.11.0
    println(os.zip)

    val pluginModule = ctx.evaluateConfig("HelloPlugin.pkl", classOf[Hello])
    val greeting = pluginModule.config.greeting

    val helloTask = TaskBuilder[String]("hello2")
      .dependsOn(ctx.coreTasks.compile)
      .build { taskCtx =>
        taskCtx.log.info(greeting)
        greeting
      }

    Right(PluginSetup(Seq(helloTask)))
  }
}
