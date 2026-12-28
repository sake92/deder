package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.DataClass

/** What a plugin contributes to the build, returned from [[DederPlugin.init]]:
  * {{{
  * Right(PluginSetup(Seq(generateTask, checkTask)))
  * }}}
  *
  * New kinds of contributions are added as `withX` methods, so this class can grow without breaking compiled plugins.
  */
final class PluginSetup private (val tasks: Seq[PluginTask[?]]) extends DataClass {

  /** Replaces the tasks the plugin adds to the build. */
  def withTasks(tasks: Seq[PluginTask[?]]): PluginSetup = new PluginSetup(tasks)

  protected def fields: Product = Tuple1(tasks)

  override def toString: String = s"PluginSetup(tasks = ${tasks.map(_.name).mkString(", ")})"
}

object PluginSetup {

  /** Contributes nothing, e.g. for sidecar plugins. */
  val empty: PluginSetup = new PluginSetup(Seq.empty)

  /** Adds `tasks` to the build. */
  def apply(tasks: Seq[PluginTask[?]]): PluginSetup = new PluginSetup(tasks)
}
