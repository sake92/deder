package ba.sake.deder.plugin.internal

import ba.sake.tupson.JsonRW
import ba.sake.deder.config.DederProject.{DederModule, ModuleType}
import ba.sake.deder.plugin.{Hashable, TaskContext, TaskRef}

/** Everything Deder needs to run a plugin task. Internal: may change in any release, do not use it in plugins. */
private[deder] final case class TaskSpec[T](
    name: String,
    kind: TaskSpec.Kind,
    deps: Vector[TaskRef[?]],
    description: String,
    category: String,
    supportedModuleTypes: Set[ModuleType],
    enabled: DederModule => Boolean,
    singleton: Boolean,
    cached: Boolean,
    cacheVersion: Int,
    jsonRW: JsonRW[T],
    hashable: Hashable[T],
    execute: TaskContext[Tuple] => T
)

private[deder] object TaskSpec {
  enum Kind {
    case Standard, SourceFiles, SourceGenerator, ResourceGenerator
  }
}
