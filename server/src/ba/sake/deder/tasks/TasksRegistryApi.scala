package ba.sake.deder.tasks

import ba.sake.tupson.{*, given}
import ba.sake.deder.config.DederProject.ModuleType

given JsonRW[ModuleType] =
  JsonRW[String].emap { s =>
    try Right(ModuleType.valueOf(s))
    catch case _: IllegalArgumentException => Left(s"Invalid ModuleType: $s")
  }(_.name())

trait TasksRegistryApi {
  /** All registered tasks (built-in + plugins), across all modules. */
  def allTasks: Seq[TaskInfo]

  /** Tasks compatible with a given module type.
    * Includes tasks whose `supportedModuleTypes` is empty (all types) or contains the given type.
    * Does NOT apply per-module `enabled` filtering — that requires a specific `DederModule`.
    */
  def tasksFor(moduleType: ModuleType): Seq[TaskInfo]
}

case class TaskInfo(
    name: String,
    description: String,
    category: String,
    kind: TaskKind,
    supportedModuleTypes: Seq[ModuleType],
    transitive: Boolean,
    singleton: Boolean,
    internal: Boolean,
    featureTags: Seq[FeatureTag]
) derives JsonRW
