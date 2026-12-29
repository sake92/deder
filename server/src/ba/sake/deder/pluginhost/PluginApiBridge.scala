package ba.sake.deder.pluginhost

import java.util.IdentityHashMap
import com.typesafe.scalalogging.StrictLogging
import org.pkl.core.PObject
import ba.sake.tupson.JsonRW
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject
import scala.jdk.CollectionConverters.*
import ba.sake.deder.config.DederProject.{DederModule, JavaModule, ModuleType}
import ba.sake.deder.testing.{DederTestResults, DiscoveredFrameworkTests, ForkedTests, JsonableFingerprint}
import ba.sake.deder.deps.Dependency
import ba.sake.deder.plugin as api
import ba.sake.deder.plugin.internal.TaskSpec
import ba.sake.deder.publish.{PomSettings, PublishTasks}
import ba.sake.deder.scalajs.ScalaJsTasks
import ba.sake.deder.scalanative.ScalaNativeTasks

/** A built-in task exposed to plugins, with its result converted to the plugin API type. */
final class CoreTaskRef[I, T](val task: AbstractTask[I], val toApi: I => T) extends api.TaskRef[T] {
  def name: String = task.name
  override def toString: String = s"CoreTaskRef($name)"
}

object CoreTaskRef {
  def same[T](task: AbstractTask[T]): CoreTaskRef[T, T] = CoreTaskRef(task, identity)
}

/** Conversions between internal types and plugin API types. */
object PluginApiConversions {
  def toApi(dependency: Dependency): api.Dependency =
    api.Dependency(dependency.coursierDep.toString, dependency.scalaParameters.scalaVersion)
      .withPlatform(dependency.scalaParameters.platform)
      .withBoms(dependency.boms)
      .withForcedVersions(dependency.forcedVersions)

  def fromApi(dependency: api.Dependency): Dependency =
    Dependency.make(dependency.declaration, dependency.scalaVersion, dependency.platform)
      .copy(boms = dependency.boms, forcedVersions = dependency.forcedVersions)

  def toApi(pom: PomSettings): api.ArtifactCoordinates =
    api.ArtifactCoordinates(pom.groupId, pom.artifactId, pom.version)

  def toApi(result: CompileResult): api.CompileResult =
    api.CompileResult(
      classesDir = result.classesDir.absPath,
      diagnostics = result.diagnostics.flatMap(file => file.diagnostics.map(d => toApi(file.file, d)))
    )

  private def toApi(file: DederPath, diagnostic: CompileDiagnostic): api.CompileDiagnostic = {
    val severity = diagnostic.severity match {
      case CompileSeverity.Error                       => api.CompileDiagnostic.Error
      case CompileSeverity.Warning                     => api.CompileDiagnostic.Warning
      case CompileSeverity.Info | CompileSeverity.Hint => api.CompileDiagnostic.Info
    }
    // internal lines and columns start at 0
    api
      .CompileDiagnostic(severity, diagnostic.message)
      .withFile(Some(file.absPath))
      .withPosition(
        line = Some(diagnostic.range.startLine + 1),
        column = Some(diagnostic.range.startChar + 1),
        offset = None
      )
  }

  def paths(paths: Seq[DederPath]): Seq[os.Path] = paths.map(_.absPath)

  def toApi(tests: Seq[DiscoveredFrameworkTests]): api.DiscoveredTests =
    api.DiscoveredTests(
      suiteNames = tests.flatMap(_.testClasses.map(_.className)).distinct,
      frameworks = tests.map { framework =>
        val suites = framework.testClasses.map(t => api.DiscoveredSuite(t.className, toApi(t.fingerprint)))
        api.DiscoveredFramework(framework.frameworkName, framework.frameworkClassName, suites)
      },
      underlying = tests
    )

  def toApi(fingerprint: JsonableFingerprint): api.TestFingerprint = fingerprint match {
    case JsonableFingerprint.Subclass(superclassName, isModule, requireNoArgConstructor) =>
      api.TestFingerprint.subclass(superclassName, isModule, requireNoArgConstructor)
    case JsonableFingerprint.Annotated(annotationName, isModule) =>
      api.TestFingerprint.annotated(annotationName, isModule)
  }

  def fromApi(tests: api.DiscoveredTests): Seq[DiscoveredFrameworkTests] =
    tests.underlying.asInstanceOf[Seq[DiscoveredFrameworkTests]]

  def toApi(results: DederTestResults): api.TestResults =
    api.TestResults(
      total = results.total,
      passed = results.passed,
      failed = results.failed,
      errors = results.errors,
      skipped = results.skipped,
      durationMillis = results.duration,
      failedTestNames = results.failedTestNames
    )
}

class CoreTasksBridge(coreTasks: CoreTasks, publishTasks: PublishTasks) extends api.CoreTasks {
  import PluginApiConversions.*

  val scalaVersion: api.TaskRef[String] = CoreTaskRef.same(coreTasks.scalaVersionTask)
  val javaHome: api.TaskRef[Option[os.Path]] = CoreTaskRef.same(coreTasks.javaHomeTask)
  val sources: api.TaskRef[Seq[os.Path]] = CoreTaskRef(coreTasks.sourcesTask, paths)
  val sourceFiles: api.TaskRef[Seq[os.Path]] = CoreTaskRef(coreTasks.sourceFilesTask, paths)
  val resources: api.TaskRef[Seq[os.Path]] = CoreTaskRef(coreTasks.resourcesTask, paths)
  val allDependencies: api.TaskRef[Seq[api.Dependency]] =
    CoreTaskRef(coreTasks.allDependenciesTask, _.map(d => toApi(d)))
  val scalacOptions: api.TaskRef[Seq[String]] = CoreTaskRef.same(coreTasks.scalacOptionsTask)
  val scalacPlugins: api.TaskRef[Seq[os.Path]] = CoreTaskRef(coreTasks.scalacPluginsTask, _.files)
  val compile: api.TaskRef[api.CompileResult] = CoreTaskRef(coreTasks.compileTask, (result: CompileResult) => toApi(result))
  val compileClasspath: api.TaskRef[Seq[os.Path]] = CoreTaskRef.same(coreTasks.compileClasspathTask)
  val runClasspath: api.TaskRef[Seq[os.Path]] = CoreTaskRef.same(coreTasks.runClasspathTask)
  val mainClass: api.TaskRef[Option[String]] = CoreTaskRef.same(coreTasks.finalMainClassTask)
  val testClasses: api.TaskRef[api.DiscoveredTests] = CoreTaskRef(coreTasks.testClassesTask, (tests: Seq[DiscoveredFrameworkTests]) => toApi(tests))
  val jar: api.TaskRef[os.Path] = CoreTaskRef(publishTasks.jarTask, _.absPath)
  val publishCoordinates: api.TaskRef[Option[api.ArtifactCoordinates]] =
    CoreTaskRef(publishTasks.pomSettingsTask, _.map(p => toApi(p)))
}

class ScalaJsTasksBridge(scalaJsTasks: ScalaJsTasks) extends api.ScalaJsTasks {
  val fastLinkJs: api.TaskRef[api.JsLinkOutput] =
    CoreTaskRef(scalaJsTasks.fastLinkJsTask, path => api.JsLinkOutput(path.absPath))
  val fullLinkJs: api.TaskRef[api.JsLinkOutput] =
    CoreTaskRef(scalaJsTasks.fullLinkJsTask, path => api.JsLinkOutput(path.absPath))
}

class ScalaNativeTasksBridge(scalaNativeTasks: ScalaNativeTasks) extends api.ScalaNativeTasks {
  val fastNativeLink: api.TaskRef[api.NativeLinkOutput] =
    CoreTaskRef(scalaNativeTasks.fastNativeLinkTask, path => api.NativeLinkOutput(path.absPath))
  val fullNativeLink: api.TaskRef[api.NativeLinkOutput] =
    CoreTaskRef(scalaNativeTasks.fullNativeLinkTask, path => api.NativeLinkOutput(path.absPath))
}

/** What the server offers to plugins: the built-in tasks they can depend on, and its compiler. */
final class PluginHostServices(
    val coreTasks: api.CoreTasks,
    val scalaJsTasks: api.ScalaJsTasks,
    val scalaNativeTasks: api.ScalaNativeTasks,
    val compiler: PluginCompiler
)

/** Logs to the server log, prefixed with the plugin id. Used during plugin init, when there is no client. */
final class ServerLogLogger(prefix: String) extends api.Logger with StrictLogging {
  def error(message: String): Unit = logger.error(s"[$prefix] $message")
  def warn(message: String): Unit = logger.warn(s"[$prefix] $message")
  def info(message: String): Unit = logger.info(s"[$prefix] $message")
  def debug(message: String): Unit = logger.debug(s"[$prefix] $message")
}

/** Logs to the client (and the server log), attributed to a module. */
final class NotificationsLogger(notifications: ServerNotificationsLogger, moduleId: String) extends api.Logger {
  def error(message: String): Unit = notifications.add(ServerNotification.logError(message, Some(moduleId)))
  def warn(message: String): Unit = notifications.add(ServerNotification.logWarning(message, Some(moduleId)))
  def info(message: String): Unit = notifications.add(ServerNotification.logInfo(message, Some(moduleId)))
  def debug(message: String): Unit = notifications.add(ServerNotification.logDebug(message, Some(moduleId)))
}

final class PluginContextImpl(
    pluginId: String,
    pluginObject: PObject,
    val project: DederProject,
    val projectRoot: os.Path,
    services: PluginHostServices
) extends api.PluginContext {
  lazy val configText: String = PluginConfigs.configText(pluginObject)
  def evaluateConfig[T](clazz: Class[T]): T = PluginConfigs.map(pluginObject, clazz)
  def dederVersion: String = Option(DederGlobals.version).getOrElse("unknown")
  def coreTasks: api.CoreTasks = services.coreTasks
  def scalaJsTasks: api.ScalaJsTasks = services.scalaJsTasks
  def scalaNativeTasks: api.ScalaNativeTasks = services.scalaNativeTasks
  val log: api.Logger = ServerLogLogger(s"plugin $pluginId")
}

final class TaskContextImpl[Deps <: Tuple](ctx: TaskExecContext[?, ?], deps: Tuple, compiler: PluginCompiler)
    extends api.TaskContext[Deps] {
  type Result = Any
  def module: DederModule = ctx.module
  def project: DederProject = ctx.project
  def projectRoot: os.Path = DederGlobals.projectRootDir
  def depResults: api.TaskDepResults[Deps] = deps.asInstanceOf[api.TaskDepResults[Deps]]
  def transitiveResults: Seq[Seq[Any]] = ctx.transitiveResults
  def args: Seq[String] = ctx.args
  def watch: Boolean = ctx.watch
  def out: os.Path = ctx.out
  val log: api.Logger = NotificationsLogger(ctx.notifications, ctx.module.id)
  def output(text: String): Unit = ctx.notifications.add(ServerNotification.Output(text))
  def runSubprocess(request: api.SubprocessRequest): Unit =
    ctx.notifications.add(ServerNotification.RunSubprocess(request.command, request.envVars, ctx.watch))
  def fetchDependencies(request: api.FetchRequest): Seq[os.Path] =
    ctx.dependencyResolver.fetchFiles(request.dependencies.map(PluginApiConversions.fromApi), Some(ctx.notifications))
  def runTests(request: api.TestRequest): api.TestResults = {
    val (jvmOptions, javaHome) = ctx.module match {
      case m: JavaModule => (m.jvmOptions.asScala.toSeq, Option(m.javaHome).map(ModulePaths.absolute(m, "javaHome", _)))
      case _             => (Seq.empty, None)
    }
    val results = ForkedTests.run(
      module = ctx.module,
      discoveredTests = PluginApiConversions.fromApi(request.tests),
      runClasspath = request.runtimeClasspath,
      jvmOptions = jvmOptions ++ request.extraJvmOptions,
      javaHome = javaHome,
      args = request.args,
      notifications = ctx.notifications,
      outDir = ctx.out
    )
    PluginApiConversions.toApi(results)
  }
  def compile(request: api.CompileRequest): api.CompileResult =
    compiler.compile(request, ctx.module, ctx.out, ctx.dependencyResolver)
}

/** Plain-text summary of plugin results, chosen at runtime since the result type is only known to the plugin. */
private object PluginResultPlainText extends PlainTextWritable[Any] {
  def write(value: Any): String = value match {
    case s: String          => s
    case p: os.Path         => p.toString
    case n: (Int | Long)    => n.toString
    case b: Boolean         => b.toString
    case o: Option[?]       => o.map(write).getOrElse("")
    case s: Seq[?]          => s.map(write).mkString("\n")
    case _                  => ""
  }
}

/** Turns the tasks of one plugin into internal tasks. Plugin tasks may depend on built-in tasks and on other tasks of
  * the same plugin.
  */
final class PluginTaskConverter(pluginId: String, compiler: PluginCompiler) {

  private case class Converted(task: Task[?, ?, ?], toApi: Any => Any)

  private val converted = IdentityHashMap[api.PluginTask[?], Converted]()

  def convert(task: api.PluginTask[?]): Task[?, ?, ?] = convertWithApi(task).task

  private def convertWithApi(pluginTask: api.PluginTask[?]): Converted = {
    val existing = converted.get(pluginTask)
    if existing != null then existing
    else {
      val result = build(pluginTask.spec.asInstanceOf[TaskSpec[Any]])
      converted.put(pluginTask, result)
      result
    }
  }

  private def depsOf(spec: TaskSpec[?]): Seq[(AbstractTask[?], Any => Any)] = spec.deps.map {
    case ref: CoreTaskRef[?, ?] => (ref.task, ref.toApi.asInstanceOf[Any => Any])
    case pt: api.PluginTask[?] =>
      val c = convertWithApi(pt)
      (c.task, c.toApi)
    case other =>
      throw IllegalArgumentException(
        s"Task '${spec.name}' of plugin '$pluginId' depends on '${other.name}', which is not a Deder task"
      )
  }

  private def build(spec: TaskSpec[Any]): Converted = {
    val deps = depsOf(spec)
    val taskDeps = Tuple.fromArray(deps.map(_._1).toArray[Object])
    val toApiFns = deps.map(_._2)
    val enabled: PartialFunction[DederModule, Boolean] = { case m => spec.enabled(m) }
    def apiContext(ctx: TaskExecContext[?, ?]): api.TaskContext[Tuple] = {
      val values = ctx.depResults.productIterator.toSeq.zip(toApiFns).map((v, f) => f(v))
      TaskContextImpl[Tuple](ctx, Tuple.fromArray(values.toArray[Any]), compiler)
    }
    given taskDepsEv: (TaskDeps[Tuple] =:= true) = <:<.refl[true].asInstanceOf[TaskDeps[Tuple] =:= true]

    spec.kind match {
      case TaskSpec.Kind.SourceFiles =>
        val task = SourceFilesTask(
          name = spec.name,
          execute = ctx => spec.execute(apiContext(ctx)).asInstanceOf[Seq[os.Path]].map(DederPath(_)),
          supportedModuleTypes = spec.supportedModuleTypes,
          enabled = enabled,
          description = spec.description,
          category = spec.category
        )
        Converted(task, v => PluginApiConversions.paths(v.asInstanceOf[Seq[DederPath]]))

      case TaskSpec.Kind.ConfigValue =>
        given JsonRW[Any] = spec.jsonRW
        given api.Hashable[Any] = spec.hashable.asInstanceOf[api.Hashable[Any]]
        val task = ConfigValueTask[Any](
          name = spec.name,
          execute = ctx => spec.execute(apiContext(ctx)),
          supportedModuleTypes = spec.supportedModuleTypes,
          enabled = enabled,
          description = spec.description,
          category = spec.category,
          plainText = PluginResultPlainText
        )
        Converted(task, identity)

      case TaskSpec.Kind.SourceGenerator | TaskSpec.Kind.ResourceGenerator =>
        val kind =
          if spec.kind == TaskSpec.Kind.SourceGenerator then TaskKind.SourceGenerator else TaskKind.ResourceGenerator
        val task = makeTask[DederPath](
          spec,
          taskDeps,
          kind,
          enabled,
          ctx => DederPath(spec.execute(apiContext(ctx)).asInstanceOf[os.Path])
        )
        Converted(task, v => v.asInstanceOf[DederPath].absPath)

      case TaskSpec.Kind.Standard =>
        given JsonRW[Any] = spec.jsonRW
        given api.Hashable[Any] = spec.hashable.asInstanceOf[api.Hashable[Any]]
        val task = makeTask[Any](spec, taskDeps, TaskKind.Standard, enabled, ctx => spec.execute(apiContext(ctx)))(using
          summon[JsonRW[Any]],
          summon[api.Hashable[Any]],
          summon[TaskDeps[Tuple] =:= true],
          resultSummarizable(spec)
        )
        Converted(task, identity)
    }
  }

  private def resultSummarizable(spec: TaskSpec[Any]): Summarizable[Any, MultiModuleResults[Any]] = {
    given JsonRW[Any] = spec.jsonRW
    given PlainTextWritable[Any] = PluginResultPlainText
    summon[Summarizable[Any, MultiModuleResults[Any]]]
  }

  private def makeTask[T](
      spec: TaskSpec[?],
      taskDeps: Tuple,
      kind: TaskKind,
      enabled: PartialFunction[DederModule, Boolean],
      execute: TaskExecContext[T, Tuple] => T
  )(using
      jsonRW: JsonRW[T],
      hashable: api.Hashable[T],
      ev: TaskDeps[Tuple] =:= true,
      summarizable: Summarizable[T, MultiModuleResults[T]]
  ): Task[T, Tuple, MultiModuleResults[T]] =
    if spec.cached then
      CachedTask[T, Tuple, MultiModuleResults[T]](
        name = spec.name,
        execute = execute,
        taskDeps = taskDeps,
        transitive = spec.transitive,
        singleton = spec.singleton,
        supportedModuleTypes = spec.supportedModuleTypes,
        enabled = enabled,
        description = spec.description,
        category = spec.category,
        kind = kind,
        cacheVersion = spec.cacheVersion,
        usesArgs = true // the plugin API doesn't say whether a task reads them
      )
    else
      TaskImpl[T, Tuple, MultiModuleResults[T]](
        name = spec.name,
        execute = execute,
        taskDeps = taskDeps,
        transitive = spec.transitive,
        singleton = spec.singleton,
        supportedModuleTypes = spec.supportedModuleTypes,
        enabled = enabled,
        description = spec.description,
        category = spec.category,
        kind = kind
      )
}
