package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.TaskSpec

/** A task that other tasks can depend on, producing a result of type `T` per module: either a built-in task (see
  * [[CoreTasks]]) or a [[PluginTask]]. Plugins cannot implement it.
  */
abstract class TaskRef[T] private[deder] () {
  def name: String
}

/** A task defined by a plugin, built with [[TaskBuilder]] or [[SourceFilesTaskBuilder]]. */
final class PluginTask[T] private[plugin] (private[deder] val spec: TaskSpec[T]) extends TaskRef[T] {
  def name: String = spec.name
  override def toString: String = s"PluginTask($name)"
}

object PluginTask {

  private[plugin] def of[T, Deps <: Tuple](
      spec: TaskSpec[T],
      execute: TaskContext[Deps] { type Result = T } => T
  ): PluginTask[T] = {
    require(!spec.name.isBlank, "Task name must not be blank")
    new PluginTask(spec.copy(execute = execute.asInstanceOf[TaskContext[Tuple] => T]))
  }
}
