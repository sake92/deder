package {{package}}

import ba.sake.deder.plugin.*

class {{className}}Impl extends DederPlugin {
  // must match `id` in resources/{{className}}.pkl
  def id: String = "{{name}}"

  // called whenever the plugin is (re)loaded
  override def init(ctx: PluginContext): Either[String, PluginSetup] = {
    val helloTask = TaskBuilder[String]("hello")
      .withDescription("Says hello to a module")
      .build { taskCtx =>
        val message = s"Hello from {{name}}, module ${taskCtx.module.id}!"
        taskCtx.log.info(message)
        message
      }
    Right(PluginSetup(Seq(helloTask)))
  }
}
