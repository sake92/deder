package ba.sake.deder.plugin

import scala.Tuple.:*
import ba.sake.tupson.JsonRW
import ba.sake.deder.config.DederProject.{DederModule, ModuleType}
import ba.sake.deder.plugin.internal.TaskSpec

/** Builds a [[PluginTask]]:
  * {{{
  * val hello = TaskBuilder[String]("hello")
  *   .withDescription("Greets")
  *   .dependsOn(ctx.coreTasks.scalaVersion)
  *   .build { taskCtx =>
  *     val Tuple1(scalaVersion) = taskCtx.depResults
  *     s"Hello from Scala $scalaVersion"
  *   }
  * }}}
  *
  * Every option is a `withX` method, so new options can be added without breaking compiled plugins.
  *
  * @tparam T
  *   result type of the task, needs a `JsonRW` (results are cached and shown in JSON output). Its [[Hashable]]
  *   decides when dependent tasks see a change: by default the JSON is hashed, so a result holding paths should have a
  *   `Hashable` that hashes their contents (see [[Hashable.by]]).
  * @tparam Deps
  *   tasks this task depends on, tracked by [[dependsOn]]
  */
final class TaskBuilder[T, Deps <: Tuple] private (spec: TaskSpec[T]) {

  /** Adds a dependency: its result is the next element of [[TaskContext.depResults]]. Dependencies run before this
    * task, for the same module.
    */
  def dependsOn[D](task: TaskRef[D]): TaskBuilder[T, Deps :* TaskRef[D]] =
    new TaskBuilder(spec.copy(deps = spec.deps ++ Seq(task)))

  /** Shown in `deder tasks`. */
  def withDescription(description: String): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(description = description))

  /** Groups the task in `deder tasks`. */
  def withCategory(category: String): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(category = category))

  /** Module types the task exists for. Empty (the default) means all module types. */
  def withSupportedModuleTypes(moduleTypes: Set[ModuleType]): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(supportedModuleTypes = moduleTypes))

  /** Decides per module whether the task exists for it. Enabled for all modules by default. */
  def withEnabled(enabled: DederModule => Boolean): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(enabled = enabled))

  /** A singleton task can run for only one module per invocation, e.g. a task that starts a server. */
  def withSingleton(singleton: Boolean): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(singleton = singleton))

  /** A cached task runs again only when the results of its dependencies or its args change. Needs at least one
    * dependency.
    */
  def withCached(cached: Boolean): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(cached = cached))

  /** Bump it when a new plugin version makes results cached by an older one unusable. Starts at 0. */
  def withCacheVersion(version: Int): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(cacheVersion = version))

  /** @throws IllegalArgumentException if the options are invalid, e.g. a cached task without dependencies */
  def build(execute: TaskContext[Deps] => T): PluginTask[T] = {
    require(!spec.name.isBlank, "Task name must not be blank")
    if spec.kind == TaskSpec.Kind.SourceFiles then {
      require(spec.deps.isEmpty, s"Source files task '${spec.name}' cannot have dependencies")
      require(!spec.cached, s"Source files task '${spec.name}' cannot be cached, it runs on every change")
    }
    require(!spec.cached || spec.deps.nonEmpty, s"Cached task '${spec.name}' needs at least one dependency")
    new PluginTask(spec.copy(execute = execute.asInstanceOf[TaskContext[Tuple] => T]))
  }
}

object TaskBuilder {

  /** A regular task. */
  def apply[T](name: String)(using JsonRW[T], Hashable[T]): TaskBuilder[T, EmptyTuple] =
    make(name, TaskSpec.Kind.Standard)

  /** Lists source files the plugin reads, e.g. `.proto` files. Deder runs it on every build and, in watch mode, on
    * every file change, and dependent tasks run again when the files change. It cannot have dependencies.
    */
  def sourceFiles(name: String): TaskBuilder[Seq[os.Path], EmptyTuple] =
    make(name, TaskSpec.Kind.SourceFiles)

  /** Generates sources into the returned directory; the module compiles them together with its own sources. */
  def sourceGenerator(name: String): TaskBuilder[os.Path, EmptyTuple] =
    make(name, TaskSpec.Kind.SourceGenerator)

  /** Generates resources into the returned directory; they are added to the module's resources. */
  def resourceGenerator(name: String): TaskBuilder[os.Path, EmptyTuple] =
    make(name, TaskSpec.Kind.ResourceGenerator)

  private def make[T](name: String, kind: TaskSpec.Kind)(using
      jsonRW: JsonRW[T],
      hashable: Hashable[T]
  ): TaskBuilder[T, EmptyTuple] =
    new TaskBuilder(
      TaskSpec[T](
        name = name,
        kind = kind,
        deps = Vector.empty,
        description = "",
        category = "",
        supportedModuleTypes = Set.empty,
        enabled = _ => true,
        singleton = false,
        cached = false,
        cacheVersion = 0,
        jsonRW = jsonRW,
        hashable = hashable,
        execute = _ => throw new IllegalStateException(s"Task '$name' was not built")
      )
    )
}
