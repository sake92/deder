package ba.sake.deder.tasks

import ba.sake.deder.core.*
import ba.sake.deder.plugin.Hashable

import ba.sake.deder.plugin.internal.HashUtils

import scala.util.control.Breaks.{break, breakable}
import scala.Tuple.:*
import java.time.Duration
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import os.write.over
import ba.sake.tupson.{*, given}
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.{DederModule, ModuleType}
import ba.sake.deder.deps.DependencyResolverApi

enum TaskKind derives JsonRW {
  case Standard, SourceGenerator, ResourceGenerator
}

case class TaskBuilder[T: JsonRW: Hashable, Deps <: Tuple, S] private (
    name: String,
    taskDeps: Deps,
    // if it triggers upstream modules task with same name
    transitive: Boolean,
    singleton: Boolean,
    supportedModuleTypes: Set[ModuleType],
    enabled: PartialFunction[DederModule, Boolean],
    description: String,
    category: String,
    kind: TaskKind,
    internal: Boolean
)(using ev: TaskDeps[Deps] =:= true, summarizable: Summarizable[T, S]) {
  def dependsOn[T2](t: AbstractTask[T2]): TaskBuilder[T, Deps :* AbstractTask[T2], S] =
    TaskBuilder(name, taskDeps :* t, transitive, singleton, supportedModuleTypes, enabled, description, category, kind, internal)

  def withDescription(value: String): TaskBuilder[T, Deps, S] =
    copy(description = value)

  def build(execute: TaskExecContext[T, Deps] => T): Task[T, Deps, S] =
    TaskImpl(
      name,
      execute,
      taskDeps,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled = enabled,
      description = description,
      category = category,
      kind = kind,
      internal = internal
    )

  def buildSummarized[S2](
      execute: TaskExecContext[T, Deps] => T,
      isResultSuccessful: T => Boolean = _ => true
  )(using Summarizable[T, S2]): Task[T, Deps, S2] =
    TaskImpl(
      name,
      execute,
      taskDeps,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled = enabled,
      description = description,
      category = category,
      kind = kind,
      isResultSuccessful = isResultSuccessful,
      internal = internal
    )
}

object TaskBuilder {
  def make[T: JsonRW: Hashable](
      name: String,
      // if it triggers upstream modules task with same name
      transitive: Boolean = false,
      singleton: Boolean = false,
      supportedModuleTypes: Set[ModuleType] = Set.empty,
      enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
      category: String = "",
      kind: TaskKind = TaskKind.Standard,
      internal: Boolean = false
  )(using Summarizable[T, MultiModuleResults[T]]): TaskBuilder[T, EmptyTuple, MultiModuleResults[T]] =
    new TaskBuilder[T, EmptyTuple, MultiModuleResults[T]](
      name,
      EmptyTuple,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled,
      "",
      category,
      kind,
      internal
    )

}

case class CachedTaskBuilder[T: JsonRW: Hashable, Deps <: Tuple, S] private (
    name: String,
    taskDeps: Deps,
    // if it triggers upstream modules task with same name
    transitive: Boolean,
    singleton: Boolean,
    supportedModuleTypes: Set[ModuleType],
    enabled: PartialFunction[DederModule, Boolean],
    description: String,
    category: String,
    kind: TaskKind,
    internal: Boolean,
    cliReplayFn: Option[(T, String, ServerNotificationsLogger) => Unit] = None,
    cacheVersion: Int = 0,
    usesArgs: Boolean = false
)(using ev: TaskDeps[Deps] =:= true, summarizable: Summarizable[T, S]) {
  def dependsOn[T2](t: AbstractTask[T2]): CachedTaskBuilder[T, Deps :* AbstractTask[T2], S] =
    CachedTaskBuilder(
      name,
      taskDeps :* t,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled,
      description,
      category,
      kind,
      internal,
      cliReplayFn,
      cacheVersion,
      usesArgs
    )

  def withCliReplay(f: (T, String, ServerNotificationsLogger) => Unit): CachedTaskBuilder[T, Deps, S] =
    CachedTaskBuilder(
      name,
      taskDeps,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled,
      description,
      category,
      kind,
      internal,
      cliReplayFn = Some(f),
      cacheVersion = cacheVersion,
      usesArgs = usesArgs
    )

  def withDescription(value: String): CachedTaskBuilder[T, Deps, S] =
    copy(description = value)

  /** Bump when changed task behavior makes previously cached results unsuitable for reuse.
    * Version 0 preserves the original cache key; Deder upgrades alone do not invalidate caches.
    */
  def withCacheVersion(version: Int): CachedTaskBuilder[T, Deps, S] =
    copy(cacheVersion = version)

  /** For tasks that read `ctx.args`: they run again when the arguments change. Without it, the task sees no arguments
    * and its cached result is reused whatever the arguments of the command are, e.g. `compile` before `test MySuite`.
    */
  def withArgs: CachedTaskBuilder[T, Deps, S] =
    copy(usesArgs = true)

  /** Requires nonempty dependencies because caching only makes sense if there are inputs to hash. If there are no
    * dependencies, the task will always execute...
    */
  def build(execute: TaskExecContext[T, Deps] => T)(using Deps <:< NonEmptyTuple): Task[T, Deps, S] =
    CachedTask(
      name,
      execute,
      taskDeps,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled = enabled,
      description = description,
      category = category,
      kind = kind,
      internal = internal,
      cliReplayFn = cliReplayFn,
      cacheVersion = cacheVersion,
      usesArgs = usesArgs
    )

  /** Like [[build]], but attaches a custom summary type `S2` instead of the default `MultiModuleResults[T]`. Requires
    * nonempty dependencies (caching needs inputs to hash).
    */
  def buildSummarized[S2](
      execute: TaskExecContext[T, Deps] => T,
      isResultSuccessful: T => Boolean = (_: T) => true,
      isResultReusable: T => Boolean = (_: T) => true,
      canStartEarly: Option[(TaskDepResults[Deps], Seq[T]) => Boolean] = None
  )(using Deps <:< NonEmptyTuple, Summarizable[T, S2]): Task[T, Deps, S2] =
    CachedTask(
      name,
      execute,
      taskDeps,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled = enabled,
      description = description,
      category = category,
      kind = kind,
      isResultSuccessful = isResultSuccessful,
      internal = internal,
      cliReplayFn = cliReplayFn,
      cacheVersion = cacheVersion,
      isResultReusable = isResultReusable,
      usesArgs = usesArgs,
      canStartEarly = canStartEarly
    )
}

object CachedTaskBuilder {
  def make[T: JsonRW: Hashable](
      name: String,
      // if it triggers upstream modules task with same name
      transitive: Boolean = false,
      singleton: Boolean = false,
      supportedModuleTypes: Set[ModuleType] = Set.empty,
      enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
      category: String = "",
      kind: TaskKind = TaskKind.Standard,
      internal: Boolean = false
  )(using Summarizable[T, MultiModuleResults[T]]): CachedTaskBuilder[T, EmptyTuple, MultiModuleResults[T]] =
    new CachedTaskBuilder[T, EmptyTuple, MultiModuleResults[T]](
      name,
      EmptyTuple,
      transitive,
      singleton,
      supportedModuleTypes,
      enabled,
      "",
      category,
      kind,
      internal
    )
}

// this is to make sure that Deps are AbstractTask-s and not arbitrary types
type TaskDeps[T <: Tuple] <: Boolean = T match {
  case EmptyTuple           => true
  case t :* AbstractTask[?] => TaskDeps[t]
  case _                    => false
}

type TaskDepResults[T <: Tuple] <: Tuple = T match {
  case EmptyTuple              => EmptyTuple
  case AbstractTask[t] *: rest => t *: TaskDepResults[rest]
}

// needs a T because of transitive results
case class TaskExecContext[T, Deps <: Tuple](
    project: DederProject,
    module: DederModule,
    depResults: TaskDepResults[Deps],
    transitiveResults: Seq[Seq[T]], // results from dependent modules
    dependentModulesTree: Seq[Seq[DederModule]], // transitive module deps, topological levels, nearest-first
    args: Seq[String], // external args, like run args
    watch: Boolean,
    notifications: ServerNotificationsLogger,
    out: os.Path,
    dependencyResolver: DependencyResolverApi,
    // This task's own cache inputsHash (hash of all dependency outputHashes + args). Set for
    // CachedTask; empty for always-run tasks. Lets a producer embed it in its result as a stable,
    // cheap "output token" (see CompileResult.inputsHash) instead of content-hashing big outputs.
    inputsHash: String = "",
    // Publishes a result that is good enough for the same task of dependent modules, before this one is done.
    // Only tasks with `canStartEarly` use it. See TasksExecutor.
    earlyResult: T => Unit = (_: T) => ()
)(using ev: TaskDeps[Deps] =:= true)

/** Public-facing base trait for a task, without exposing the `Deps` type parameter. Use this type in plugin APIs so
  * callers don't need to know (or spell out) the dependency tuple.
  */
sealed trait AbstractTask[T] {
  def name: String
  def description: String
  def category: String
  def kind: TaskKind
  def supportedModuleTypes: Set[ModuleType]
  def enabled: PartialFunction[DederModule, Boolean]
  def transitive: Boolean
  def singleton: Boolean

  /** When true, this task is hidden from listing/completion/plan output but can still be executed directly by name.
    */
  def internal: Boolean = false

  def featureTags: Seq[FeatureTag] =
    val b = Seq.newBuilder[FeatureTag]
    if this.isInstanceOf[SourceFileTask] || this.isInstanceOf[SourceFilesTask] then b += FeatureTag.SourceAware
    if this.isInstanceOf[ConfigValueTask[?]] then b += FeatureTag.ConfigAware
    if this.isInstanceOf[FanInTask[?]] then b += FeatureTag.FanIn
    if this.isInstanceOf[CachedTask[?, ?, ?]] then b += FeatureTag.Cached
    b.result()

  def isResultSuccessful: T => Boolean

  /** Called by TasksExecutor when a request is cancelled, after executeUnsafe
    * returns. CachedTask overrides this to delete its metadata.json so stale
    * partial results are not reused on the next build.
    */
  private[deder] def cleanupAfterCancellation(module: DederModule): Unit = ()
}

sealed trait Task[T, Deps <: Tuple, S](using
    val rw: JsonRW[T],
    val summarizable: Summarizable[T, S],
    ev: TaskDeps[Deps] =:= true
) extends AbstractTask[T] {
  type Res = T
  def castRes(res: Any): T = res.asInstanceOf[T]

  def taskDeps: Deps

  /** Tasks whose results should be appended to depResults at execution time, computed from the registry rather than
    * statically declared via `dependsOn`. Default: empty. Used by FanInTask to collect all tasks of a given kind for
    * the current module.
    */
  def dynamicDeps(siblingTasks: Seq[Task[?, ?, ?]], moduleType: ModuleType): Seq[Task[?, ?, ?]] = Seq.empty

  /** Tasks of other modules this task depends on, apart from the same task in `moduleDeps` modules (see `transitive`).
    * Their results are appended to depResults at execution time, in this order. Used by [[OtherModulesTask]].
    */
  def otherModulesDeps(module: DederModule): Seq[(DederModule, Task[?, ?, ?])] = Seq.empty
  def execute: TaskExecContext[T, Deps] => T
  override def isResultSuccessful: T => Boolean = _ => true
  private[deder] def executeUnsafe(
      project: DederProject,
      module: DederModule,
      depResults: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]],
      dependentModulesTree: Seq[Seq[DederModule]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolverApi,
      onEarlyResult: TaskResult[?] => Unit = _ => ()
  ): (res: TaskResult[T], changed: Boolean, fromCache: Boolean)

  /** Whether this task can start with early results of the same task in the modules it depends on. All other
    * dependencies are done.
    */
  private[deder] def canStartEarlyUnsafe(depResults: Seq[TaskResult[?]], earlyResults: Seq[TaskResult[?]]): Boolean =
    false

  /** Type-erased cross-module aggregation returning the summary value. */
  private[deder] def summarizeValueUnsafe(
      results: Seq[(String, Any)],
      failures: Seq[ModuleFailure],
      totalDuration: Duration
  ): S =
    summarizable.summarize(results.asInstanceOf[Seq[(String, T)]], failures, totalDuration)

  /** Type-erased success check for use by the execution engine */
  private[deder] def isResultSuccessfulUnsafe(result: Any): Boolean =
    isResultSuccessful(result.asInstanceOf[T])
}

class TaskImpl[T: JsonRW: Hashable, Deps <: Tuple, S](
    val name: String,
    val execute: TaskExecContext[T, Deps] => T,
    val taskDeps: Deps = EmptyTuple,
    // if it triggers upstream modules task with same name
    // the only way to reference a task across modules
    val transitive: Boolean = false,
    val singleton: Boolean = false,
    val supportedModuleTypes: Set[ModuleType] = Set.empty,
    override val enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    val description: String = "",
    val category: String = "",
    val kind: TaskKind = TaskKind.Standard,
    override val isResultSuccessful: T => Boolean = (_: T) => true,
    override val internal: Boolean = false
)(using
    summarizable: Summarizable[T, S],
    ev: TaskDeps[Deps] =:= true
) extends Task[T, Deps, S](using summon[JsonRW[T]], summarizable, ev) {
  override private[deder] def executeUnsafe(
      project: DederProject,
      module: DederModule,
      depResults: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]],
      dependentModulesTree: Seq[Seq[DederModule]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolverApi,
      onEarlyResult: TaskResult[?] => Unit
  ): (res: TaskResult[T], changed: Boolean, fromCache: Boolean) = {
    serverNotificationsLogger.add(
      ServerNotification.logDebug(s"Executing ${name}", Some(module.id))
    )
    val depResultsUnsafe = Tuple.fromArray(depResults.map(_.value).toArray).asInstanceOf[TaskDepResults[Deps]]
    val transitiveResultsUnsafe = transitiveResults.asInstanceOf[Seq[Seq[TaskResult[T]]]]
    val outDir = DederGlobals.projectRootDir / ".deder/out" / module.id / name
    val res = execute(
      TaskExecContext(
        project,
        module,
        depResultsUnsafe,
        transitiveResultsUnsafe.map(_.map(_.value)),
        dependentModulesTree,
        args,
        watch,
        serverNotificationsLogger,
        outDir,
        dependencyResolver
      )
    )
    val taskResult = TaskResult(res, "", Hashable[T].hash(res))
    serverNotificationsLogger.add(
      ServerNotification.logDebug(s"Computed result for ${name}", Some(module.id))
    )
    (taskResult, true, false)
  }

  override def toString(): String = s"TaskImpl($name)"
}

class CachedTask[T: JsonRW: Hashable, Deps <: Tuple, S](
    val name: String,
    val execute: TaskExecContext[T, Deps] => T,
    val taskDeps: Deps = EmptyTuple,
    // if it triggers upstream modules task with same name
    // the only way to reference a task across modules
    val transitive: Boolean = false,
    val singleton: Boolean = false,
    val supportedModuleTypes: Set[ModuleType] = Set.empty,
    override val enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    val description: String = "",
    val category: String = "",
    val kind: TaskKind = TaskKind.Standard,
    override val isResultSuccessful: T => Boolean = (_: T) => true,
    override val internal: Boolean = false,
    val cliReplayFn: Option[(T, String, ServerNotificationsLogger) => Unit] = None,
    val cacheVersion: Int = 0,
    // when false, the task runs again even if its inputs did not change
    val isResultReusable: T => Boolean = (_: T) => true,
    // when false, the task gets no arguments and they are not part of its cache key
    val usesArgs: Boolean = false,
    // see canStartEarlyUnsafe
    val canStartEarly: Option[(TaskDepResults[Deps], Seq[T]) => Boolean] = None
)(using
    summarizable: Summarizable[T, S],
    ev: TaskDeps[Deps] =:= true
) extends Task[T, Deps, S](using summon[JsonRW[T]], summarizable, ev) {

  override def castRes(res: Any): T = res.asInstanceOf[T]

  override private[deder] def canStartEarlyUnsafe(
      depResults: Seq[TaskResult[?]],
      earlyResults: Seq[TaskResult[?]]
  ): Boolean =
    canStartEarly.exists { f =>
      val deps = Tuple.fromArray(depResults.map(_.value).toArray).asInstanceOf[TaskDepResults[Deps]]
      f(deps, earlyResults.map(_.value.asInstanceOf[T]))
    }

  private[deder] override def executeUnsafe(
      project: DederProject,
      module: DederModule,
      depResults: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]],
      dependentModulesTree: Seq[Seq[DederModule]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolverApi,
      onEarlyResult: TaskResult[?] => Unit
  ): (res: TaskResult[T], changed: Boolean, fromCache: Boolean) = {

    serverNotificationsLogger.add(ServerNotification.logDebug(s"Executing ${name}", Some(module.id)))

    val metadataFile = DederGlobals.projectRootDir / ".deder/out" / module.id / name / "metadata.json"
    val outDir = DederGlobals.projectRootDir / ".deder/out" / module.id / name

    val allDepResults = depResults ++ transitiveResults.headOption.getOrElse(Seq.empty) // only first level for hashing
    val taskArgs = if usesArgs then args else Seq.empty
    val inputsPayload = CacheInputsHash(allDepResults.map(_.outputHash), taskArgs)
    val inputsJson = inputsPayload.toJson(spaces = 0, sort = true)
    // Keep the exact legacy key for unversioned tasks, including restored caches.
    val versionedInputs = if cacheVersion == 0 then inputsJson else s"$cacheVersion:$inputsJson"
    val inputsHash = HashUtils.hashStr(versionedInputs)

    def computeTaskResult(): TaskResult[T] = {
      // Execution may overwrite artifacts. Old metadata must not authorize them after a failed rebuild.
      java.nio.file.Files.deleteIfExists(metadataFile.toNIO)
      val depResultsUnsafe = Tuple.fromArray(depResults.map(_.value).toArray).asInstanceOf[TaskDepResults[Deps]]
      val transitiveResultsUnsafe = transitiveResults.asInstanceOf[Seq[Seq[TaskResult[T]]]]
      val res = execute(
        TaskExecContext(
          project,
          module,
          depResultsUnsafe,
          transitiveResultsUnsafe.map(_.map(_.value)),
          dependentModulesTree,
          taskArgs,
          watch,
          serverNotificationsLogger,
          outDir,
          dependencyResolver,
          inputsHash,
          early => onEarlyResult(TaskResult(early, inputsHash, Hashable[T].hash(early)))
        )
      )
      val outputHash = Hashable[T].hash(res)
      val taskResult = TaskResult(res, inputsHash, outputHash)
      CacheMetadata.write(metadataFile, taskResult.toJson(spaces = 2, sort = true))
      serverNotificationsLogger.add(
        ServerNotification.logDebug(s"Computed result for ${name}", Some(module.id))
      )
      taskResult
    }

    val cachedResult =
      if os.exists(metadataFile) then
        try Some(os.read.bytes(metadataFile).parseJson[TaskResult[T]])
        catch {
          case _: TupsonException => None // Corrupt metadata is a cache miss, not an execution retry.
        }
      else None

    cachedResult match {
      case Some(cached) if allDepResults.nonEmpty && inputsHash == cached.inputsHash && isResultReusable(cached.value) =>
        serverNotificationsLogger.add(
          ServerNotification.logDebug(s"Using cached result for ${name}", Some(module.id))
        )
        (cached, false, true)
      case _ =>
        val newRes = computeTaskResult()
        val changed = cachedResult.forall(_.outputHash != newRes.outputHash)
        (newRes, changed, false)
    }
  }

  override def toString(): String = s"CachedTask($name)"

  private[deder] override def cleanupAfterCancellation(module: DederModule): Unit = {
    val metadataFile = DederGlobals.projectRootDir / ".deder/out" / module.id / name / "metadata.json"
    if os.exists(metadataFile) then os.remove(metadataFile)
  }

}

// specialized task just for source file
// so we can easily retrigger watched tasks
class SourceFileTask(
    name: String,
    supportedModuleTypes: Set[ModuleType] = Set.empty,
    enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    execute: TaskExecContext[DederPath, EmptyTuple] => DederPath,
    description: String = "",
    category: String = "",
    override val internal: Boolean = false
) extends TaskImpl[DederPath, EmptyTuple, MultiModuleResults[DederPath]](
      name,
      execute,
      taskDeps = EmptyTuple,
      transitive = false,
      singleton = false,
      supportedModuleTypes,
      enabled = enabled,
      description,
      category,
      internal = internal
    ) {
  override def toString(): String = s"SourceFileTask($name)"
}

class SourceFilesTask(
    name: String,
    execute: TaskExecContext[Seq[DederPath], EmptyTuple] => Seq[DederPath],
    supportedModuleTypes: Set[ModuleType] = Set.empty,
    enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    description: String = "",
    category: String = "",
    override val internal: Boolean = false
) extends TaskImpl[Seq[DederPath], EmptyTuple, MultiModuleResults[Seq[DederPath]]](
      name,
      execute,
      taskDeps = EmptyTuple,
      transitive = false,
      singleton = false,
      supportedModuleTypes,
      enabled = enabled,
      description,
      category,
      internal = internal
    ) {
  override def toString(): String = s"SourceFilesTask($name)"
}

class ConfigValueTask[T: JsonRW: Hashable](
    name: String,
    execute: TaskExecContext[T, EmptyTuple] => T,
    supportedModuleTypes: Set[ModuleType] = Set.empty,
    enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    description: String = "",
    category: String = "",
    override val internal: Boolean = false,
    // shows the value when the task is run directly
    plainText: PlainTextWritable[T] = PlainTextWritable.default[T]
) extends TaskImpl[T, EmptyTuple, MultiModuleResults[T]](
      name,
      execute,
      taskDeps = EmptyTuple,
      transitive = false,
      singleton = false,
      supportedModuleTypes,
      enabled = enabled,
      description,
      category,
      internal = internal
    )(using
      summon[JsonRW[T]],
      summon[Hashable[T]],
      ConfigValueTask.summarizable(plainText),
      summon[TaskDeps[EmptyTuple] =:= true]
    ) {
  override def toString(): String = s"ConfigValueTask($name)"
}

object ConfigValueTask {
  private def summarizable[T: JsonRW](plainText: PlainTextWritable[T]): Summarizable[T, MultiModuleResults[T]] = {
    given PlainTextWritable[T] = plainText
    summon[Summarizable[T, MultiModuleResults[T]]]
  }
}

/** Aggregator task: at DAG-build time, depends on every registered task with matching `collectKind` for the current
  * module's type. Result is the Seq of contributors' results. Empty Seq if no contributors.
  */
class FanInTask[T: JsonRW: Hashable](
    val name: String,
    val collectKind: TaskKind,
    val supportedModuleTypes: Set[ModuleType] = Set.empty,
    val enabled: PartialFunction[DederModule, Boolean] = { case _ => true },
    val description: String = "",
    val category: String = "",
    override val internal: Boolean = false
)(using S: Summarizable[Seq[T], MultiModuleResults[Seq[T]]])
    extends Task[Seq[T], EmptyTuple, MultiModuleResults[Seq[T]]](using
      summon[JsonRW[Seq[T]]],
      S,
      summon[TaskDeps[EmptyTuple] =:= true]
    ) {
  val taskDeps: EmptyTuple = EmptyTuple
  val transitive: Boolean = false
  val singleton: Boolean = false
  val kind: TaskKind = TaskKind.Standard
  val execute: TaskExecContext[Seq[T], EmptyTuple] => Seq[T] = _ => Seq.empty

  override def dynamicDeps(siblingTasks: Seq[Task[?, ?, ?]], moduleType: ModuleType): Seq[Task[?, ?, ?]] =
    siblingTasks.filter { t =>
      t.kind == collectKind &&
      (t.supportedModuleTypes.isEmpty || t.supportedModuleTypes.contains(moduleType))
    }

  override private[deder] def executeUnsafe(
      project: DederProject,
      module: DederModule,
      depResults: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]],
      dependentModulesTree: Seq[Seq[DederModule]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolverApi,
      onEarlyResult: TaskResult[?] => Unit
  ): (res: TaskResult[Seq[T]], changed: Boolean, fromCache: Boolean) = {
    serverNotificationsLogger.add(ServerNotification.logDebug(s"Executing ${name}", Some(module.id)))
    val collected =
      try depResults.map(_.value.asInstanceOf[T])
      catch {
        case e: ClassCastException =>
          serverNotificationsLogger.add(
            ServerNotification.logError(
              s"Task ${name} failed because it returns wrong result type for ${collectKind}. This is likely a plugin bug, please report it to the plugin author.",
              Some(module.id),
              source = Some("server")
            )
          )
          throw e
      }
    val outputHash = Hashable[Seq[T]].hash(collected)
    (TaskResult(collected, "", outputHash), true, false)
  }

  override def toString(): String = s"FanInTask($name, kind=$collectKind)"
}

/** Results of `task` in the modules that a module refers to by something other than `moduleDeps`, e.g. the modules it
  * uses as annotation processors.
  */
class OtherModulesTask[T: JsonRW: Hashable](
    val name: String,
    modules: DederModule => Seq[DederModule],
    // by name: it can be a task defined later, that itself needs the results of this one in its own module
    task: => Task[T, ?, ?],
    val description: String = "",
    val category: String = "",
    override val internal: Boolean = false
)(using S: Summarizable[Seq[T], MultiModuleResults[Seq[T]]])
    extends Task[Seq[T], EmptyTuple, MultiModuleResults[Seq[T]]](using
      summon[JsonRW[Seq[T]]],
      S,
      summon[TaskDeps[EmptyTuple] =:= true]
    ) {
  val taskDeps: EmptyTuple = EmptyTuple
  val transitive: Boolean = false
  val singleton: Boolean = false
  val kind: TaskKind = TaskKind.Standard
  val supportedModuleTypes: Set[ModuleType] = Set.empty
  val enabled: PartialFunction[DederModule, Boolean] = { case _ => true }
  val execute: TaskExecContext[Seq[T], EmptyTuple] => Seq[T] = _ => Seq.empty

  override def otherModulesDeps(module: DederModule): Seq[(DederModule, Task[?, ?, ?])] =
    modules(module).map(_ -> task)

  override private[deder] def executeUnsafe(
      project: DederProject,
      module: DederModule,
      depResults: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]],
      dependentModulesTree: Seq[Seq[DederModule]],
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      dependencyResolver: DependencyResolverApi,
      onEarlyResult: TaskResult[?] => Unit
  ): (res: TaskResult[Seq[T]], changed: Boolean, fromCache: Boolean) = {
    serverNotificationsLogger.add(ServerNotification.logDebug(s"Executing ${name}", Some(module.id)))
    val collected = depResults.map(_.value.asInstanceOf[T])
    (TaskResult(collected, "", Hashable[Seq[T]].hash(collected)), true, false)
  }

  override def toString(): String = s"OtherModulesTask($name, task=${task.name})"
}

// dynamic, for each module
class TaskInstance(
    val module: DederModule,
    val task: Task[?, ?, ?],
    val lock: ReentrantLock
) {
  def moduleId: String = module.id

  def id: String = s"${moduleId}.${task.name}"

  override def equals(that: Any): Boolean =
    that match {
      case other: TaskInstance => this.id == other.id
      case _                   => false
    }

  override def hashCode(): Int = id.hashCode

  override def toString(): String = s"TaskInstance(${id}, ${task})"
}

object TaskInstance {
  def apply(module: DederModule, task: Task[?, ?, ?]): TaskInstance =
    new TaskInstance(module, task, new ReentrantLock())
}

private case class CacheInputsHash(depOutputHashes: Seq[String], args: Seq[String]) derives JsonRW

enum FeatureTag(val emoji: String, val jsonKey: String, val description: String) derives JsonRW:
  case SourceAware extends FeatureTag("📁", "source-aware", "watches sources")
  case ConfigAware extends FeatureTag("🔧", "config-aware", "watches config")
  case FanIn extends FeatureTag("🔀", "fan-in", "fan-in")
  case Cached extends FeatureTag("⚡", "cached", "cached")
