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
    *   `Left(error)` to skip the plugin (the error is reported, other plugins still load), or `Right(tasks)` with the
    *   tasks to add to the build. Sidecar plugins (e.g. dashboards) return no tasks.
    */
  def init(ctx: PluginContext): Either[String, Seq[PluginTask[?]]] = Right(Seq.empty)

  /** Called when the plugin is unloaded, on config reload or server shutdown. */
  def close(): Unit = ()
}
