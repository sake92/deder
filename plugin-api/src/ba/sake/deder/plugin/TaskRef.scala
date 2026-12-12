package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.TaskSpec

/** A task that other tasks can depend on, producing a result of type `T` per module: either a built-in task (see
  * [[CoreTasks]]) or a [[PluginTask]]. Plugins cannot implement it.
  */
abstract class TaskRef[T] private[deder] () {
  def name: String
}

/** A task defined by a plugin, built with [[TaskBuilder]]. */
final class PluginTask[T] private[plugin] (private[deder] val spec: TaskSpec[T]) extends TaskRef[T] {
  def name: String = spec.name
  override def toString: String = s"PluginTask($name)"
}
