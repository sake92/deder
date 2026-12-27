package ba.sake.deder.plugin

import scala.Tuple.:*
import scala.annotation.implicitNotFound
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
  * Invalid combinations do not compile: [[buildCached]] needs at least one dependency, and source files tasks
  * ([[TaskBuilder.sourceFiles]]) have their own builder without `dependsOn`.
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

  /** A transitive task also runs, first, for the modules this module depends on (`moduleDeps`), and gets their
    * results in [[TaskContext.transitiveResults]]. Like the built-in `compile`, this is how a task uses results from
    * other modules. A module dependency that does not have the task (e.g. an unsupported module type) is skipped,
    * together with its own dependencies.
    */
  def withTransitive(transitive: Boolean): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(transitive = transitive))

  /** Bump it when a new plugin version makes results cached by an older one unusable. Starts at 0. Only used by
    * [[buildCached]].
    */
  def withCacheVersion(version: Int): TaskBuilder[T, Deps] =
    new TaskBuilder(spec.copy(cacheVersion = version))

  /** Builds a task that runs on every invocation. */
  def build(execute: TaskContext[Deps] { type Result = T } => T): PluginTask[T] =
    PluginTask.of(spec, execute)

  /** Builds a cached task: it runs again only when the results of its dependencies or its args change, otherwise
    * Deder reuses the stored result. Needs at least one dependency, checked when compiling.
    */
  def buildCached(execute: TaskContext[Deps] { type Result = T } => T)(using
      @implicitNotFound("A cached task needs at least one dependency: call dependsOn before buildCached")
      hasDeps: Deps <:< NonEmptyTuple
  ): PluginTask[T] =
    PluginTask.of(spec.copy(cached = true), execute)
}

/** Builds a source files task, see [[TaskBuilder.sourceFiles]]. It has no `dependsOn`: Deder runs it on every build to
  * see which files changed, so it cannot wait for other tasks.
  */
final class SourceFilesTaskBuilder private[plugin] (spec: TaskSpec[Seq[os.Path]]) {

  /** Shown in `deder tasks`. */
  def withDescription(description: String): SourceFilesTaskBuilder =
    new SourceFilesTaskBuilder(spec.copy(description = description))

  /** Groups the task in `deder tasks`. */
  def withCategory(category: String): SourceFilesTaskBuilder =
    new SourceFilesTaskBuilder(spec.copy(category = category))

  /** Module types the task exists for. Empty (the default) means all module types. */
  def withSupportedModuleTypes(moduleTypes: Set[ModuleType]): SourceFilesTaskBuilder =
    new SourceFilesTaskBuilder(spec.copy(supportedModuleTypes = moduleTypes))

  /** Decides per module whether the task exists for it. Enabled for all modules by default. */
  def withEnabled(enabled: DederModule => Boolean): SourceFilesTaskBuilder =
    new SourceFilesTaskBuilder(spec.copy(enabled = enabled))

  /** Returns the files to watch, e.g. all `.proto` files under the module's `proto` directory. */
  def build(execute: TaskContext[EmptyTuple] => Seq[os.Path]): PluginTask[Seq[os.Path]] =
    PluginTask.of(spec, execute)
}

/** Builds a config value task, see [[TaskBuilder.configValue]]. It has no `dependsOn`: Deder runs it when `deder.pkl`
  * changes to see if the config changed, so it cannot wait for other tasks.
  */
final class ConfigValueTaskBuilder[T] private[plugin] (spec: TaskSpec[T]) {

  /** Shown in `deder tasks`. */
  def withDescription(description: String): ConfigValueTaskBuilder[T] =
    new ConfigValueTaskBuilder(spec.copy(description = description))

  /** Groups the task in `deder tasks`. */
  def withCategory(category: String): ConfigValueTaskBuilder[T] =
    new ConfigValueTaskBuilder(spec.copy(category = category))

  /** Module types the task exists for. Empty (the default) means all module types. */
  def withSupportedModuleTypes(moduleTypes: Set[ModuleType]): ConfigValueTaskBuilder[T] =
    new ConfigValueTaskBuilder(spec.copy(supportedModuleTypes = moduleTypes))

  /** Decides per module whether the task exists for it. Enabled for all modules by default. */
  def withEnabled(enabled: DederModule => Boolean): ConfigValueTaskBuilder[T] =
    new ConfigValueTaskBuilder(spec.copy(enabled = enabled))

  /** Returns the config value. It is printed and stored on disk, so return a hash of values that can hold secrets. */
  def build(execute: TaskContext[EmptyTuple] { type Result = T } => T): PluginTask[T] =
    PluginTask.of(spec, execute)
}

object TaskBuilder {

  /** A regular task. */
  def apply[T](name: String)(using JsonRW[T], Hashable[T]): TaskBuilder[T, EmptyTuple] =
    make(name, TaskSpec.Kind.Standard)

  /** Lists source files the plugin reads, e.g. `.proto` files. Deder runs it on every build and, in watch mode, on
    * every file change, and dependent tasks run again when the files change. It cannot have dependencies.
    */
  def sourceFiles(name: String): SourceFilesTaskBuilder =
    new SourceFilesTaskBuilder(TaskSpec.initial[Seq[os.Path]](name, TaskSpec.Kind.SourceFiles))

  /** Reads a value from the config, usually the plugin's config for the module. Deder does not track the config a task
    * reads directly, so a cached task should depend on such a task: it runs again when the value changes, also in watch
    * mode when `deder.pkl` changes. It cannot have dependencies.
    */
  def configValue[T](name: String)(using JsonRW[T], Hashable[T]): ConfigValueTaskBuilder[T] =
    new ConfigValueTaskBuilder(TaskSpec.initial[T](name, TaskSpec.Kind.ConfigValue))

  /** Generates sources into the returned directory; the module compiles them together with its own sources. */
  def sourceGenerator(name: String): TaskBuilder[os.Path, EmptyTuple] =
    make(name, TaskSpec.Kind.SourceGenerator)

  /** Generates resources into the returned directory; they are added to the module's resources. */
  def resourceGenerator(name: String): TaskBuilder[os.Path, EmptyTuple] =
    make(name, TaskSpec.Kind.ResourceGenerator)

  private def make[T](name: String, kind: TaskSpec.Kind)(using JsonRW[T], Hashable[T]): TaskBuilder[T, EmptyTuple] =
    new TaskBuilder(TaskSpec.initial[T](name, kind))
}
