package ba.sake.deder.pluginhost

import scala.jdk.OptionConverters.*
import xsbti.compile.CompileOrder
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.{DederModule, JavaModule}
import ba.sake.deder.deps.DependencyResolverApi
import ba.sake.deder.plugin as api
import ba.sake.deder.zinc.{DederZincLogger, DiagnosticConversion, ZincCompilersCache}

/** Compiles sources for plugins ([[api.TaskContext.compile]]), with the same compilers as the `compile` task. */
final class PluginCompiler(zincCompilers: ZincCompilersCache) {

  def compile(
      request: api.CompileRequest,
      module: DederModule,
      taskOut: os.Path,
      dependencyResolver: DependencyResolverApi
  ): api.CompileResult = {
    val classesDir = request.classesDir
    // it gets deleted, so a wrong path must not reach e.g. the sources or another task's output
    require(
      classesDir != taskOut && classesDir.startsWith(taskOut),
      s"classesDir must be a directory inside the task's output directory $taskOut, but it is $classesDir"
    )
    val projectRoot = DederGlobals.projectRootDir
    val outsideSources = request.sources.filterNot(_.startsWith(projectRoot))
    require(
      outsideSources.isEmpty,
      s"Sources must be inside the project root $projectRoot: ${outsideSources.mkString(", ")}"
    )

    val javaHome = module match {
      case m: JavaModule => Option(m.javaHome).map(ModulePaths.absolute(m, "javaHome", _).toNIO)
      case _             => None
    }
    val compilerJars = dependencyResolver.fetchFiles(ZincCompilersCache.compilerDeps(request.scalaVersion))
    val zincCompiler = zincCompilers.get(request.scalaVersion, dependencyResolver)
    // The result goes to the plugin. IDEs and the user must not see errors in sources that aren't theirs.
    val notifications = ServerNotificationsLogger(_ => ())

    os.remove.all(classesDir)
    os.makeDir.all(classesDir)
    // an empty Zinc cache each time: all sources are compiled, so all their warnings are reported
    val zincCacheDir = os.temp.dir(prefix = "deder-plugin-compile")
    val semaphore = DederGlobals.compileSemaphore
    try {
      semaphore.acquire()
      try {
        val result = zincCompiler.compile(
          javaHome = javaHome,
          scalaVersion = request.scalaVersion,
          compilerJars = compilerJars,
          // javac needs to see the classes that scalac wrote
          compileClasspath = (request.classpath :+ classesDir).distinct,
          zincCacheFile = zincCacheDir / "inc_compile.zip",
          sources = request.sources,
          classesDir = classesDir,
          scalacOptions = request.scalacOptions ++ request.scalacPlugins.map(p => s"-Xplugin:$p"),
          javacOptions = request.javacOptions,
          compileOrder = CompileOrder.Mixed,
          zincLogger = DederZincLogger(notifications, module.id),
          moduleId = module.id,
          notifications = notifications
        )
        api.CompileResult(classesDir, result.problems.map(toApi))
      } finally semaphore.release()
    } finally os.remove.all(zincCacheDir)
  }

  private def toApi(problem: xsbti.Problem): api.CompileDiagnostic = {
    val severity = problem.severity match {
      case xsbti.Severity.Error => api.CompileDiagnostic.Error
      case xsbti.Severity.Warn  => api.CompileDiagnostic.Warning
      case xsbti.Severity.Info  => api.CompileDiagnostic.Info
    }
    val position = problem.position
    api
      .CompileDiagnostic(severity, DiagnosticConversion.withoutColors(problem.message))
      .withFile(position.sourceFile.toScala.map(file => os.Path(file.getAbsoluteFile)))
      .withPosition(
        line = position.line.toScala.map(_.intValue),
        column = position.pointer.toScala.map(_ + 1),
        offset = position.offset.toScala.map(_.intValue)
      )
  }
}
