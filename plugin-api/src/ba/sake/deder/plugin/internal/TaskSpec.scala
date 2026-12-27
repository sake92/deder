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
    transitive: Boolean,
    cached: Boolean,
    cacheVersion: Int,
    jsonRW: JsonRW[T],
    hashable: Hashable[T],
    execute: TaskContext[Tuple] => T
)

private[deder] object TaskSpec {

  /** A spec with the default options and no dependencies. */
  def initial[T](name: String, kind: Kind)(using jsonRW: JsonRW[T], hashable: Hashable[T]): TaskSpec[T] =
    TaskSpec[T](
      name = name,
      kind = kind,
      deps = Vector.empty,
      description = "",
      category = "",
      supportedModuleTypes = Set.empty,
      enabled = _ => true,
      singleton = false,
      transitive = false,
      cached = false,
      cacheVersion = 0,
      jsonRW = jsonRW,
      hashable = hashable,
      execute = _ => throw new IllegalStateException(s"Task '$name' was not built")
    )

  enum Kind {
    case Standard, SourceFiles, ConfigValue, SourceGenerator, ResourceGenerator
  }
}
