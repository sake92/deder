package ba.sake.deder.plugin

/** Entry point of a Deder plugin.
  *
  * Deder discovers implementations with `java.util.ServiceLoader`: list the class in
  * `META-INF/services/ba.sake.deder.plugin.DederPlugin`. The implementation must have a public no-arg constructor.
  *
  * Binary compatibility: plugins implement this trait, so Deder only ever adds methods to it that have a default
  * implementation.
  */
trait DederPlugin {

  /** Must match the `id` of the plugin in `deder.pkl`. */
  def id: String

  /** Called on every (re)load of the project.
    *
    * @return
    *   `Left(error)` if the plugin can't be used (`deder exec` then fails with the error), or `Right(setup)` with what the
    *   plugin adds to the build, e.g. `Right(PluginSetup(tasks))`.
    */
  def init(ctx: PluginContext): Either[String, PluginSetup] = Right(PluginSetup.empty)

  /** Called when the plugin is unloaded, on config reload or server shutdown. */
  def close(): Unit = ()
}
