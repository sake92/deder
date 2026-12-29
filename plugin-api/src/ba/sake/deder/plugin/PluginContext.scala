package ba.sake.deder.plugin

import ba.sake.deder.config.DederProject

/** What a plugin gets in [[DederPlugin.init]].
  *
  * Implemented by Deder, not by plugins: Deder may add methods to it in any release.
  */
trait PluginContext {

  /** The plugin's evaluated Pkl configuration (the `config` property of the plugin in `deder.pkl`), as Pkl text. */
  def configText: String

  /** Converts the plugin's evaluated entry in `deder.pkl` to `clazz`, usually the module class generated from the
    * plugin's schema module (e.g. `MyPlugin.pkl`) with pkl-codegen-java.
    */
  def evaluateConfig[T](clazz: Class[T]): T

  /** Only for plugins compiled against Deder 0.28.0 or older. Remove it when Deder's own build uses newer plugins. */
  @deprecated("Use evaluateConfig(clazz), modulePath is ignored", "0.28.1")
  def evaluateConfig[T](modulePath: String, clazz: Class[T]): T = evaluateConfig(clazz)

  /** The whole parsed project config: modules, repositories, plugins, etc. */
  def project: DederProject

  /** Absolute path of the project root, the directory that contains `deder.pkl`. */
  def projectRoot: os.Path

  /** Version of the running Deder server. */
  def dederVersion: String

  /** Built-in JVM tasks that plugin tasks may depend on. */
  def coreTasks: CoreTasks

  /** Built-in Scala.js tasks that plugin tasks may depend on. */
  def scalaJsTasks: ScalaJsTasks

  /** Built-in Scala Native tasks that plugin tasks may depend on. */
  def scalaNativeTasks: ScalaNativeTasks

  /** Logs to the server log. */
  def log: Logger
}

/** Implemented by Deder, not by plugins: Deder may add methods to it in any release. */
trait Logger {
  def error(message: String): Unit
  def warn(message: String): Unit
  def info(message: String): Unit
  def debug(message: String): Unit
}

/** Built-in JVM tasks.
  *
  * Implemented by Deder, not by plugins: Deder may add tasks to it in any release.
  */
trait CoreTasks {

  /** The module's Scala version. */
  def scalaVersion: TaskRef[String]

  /** The JDK home configured for the module, if any. */
  def javaHome: TaskRef[Option[os.Path]]

  /** Source directories. */
  def sources: TaskRef[Seq[os.Path]]

  /** Source files found in [[sources]]. */
  def sourceFiles: TaskRef[Seq[os.Path]]

  /** Resource directories. */
  def resources: TaskRef[Seq[os.Path]]

  /** Dependencies of the module, including those of the modules it depends on. */
  def allDependencies: TaskRef[Seq[Dependency]]

  /** Options passed to the Scala compiler, as configured for the module (`scalacOptions`). Empty for Java modules. */
  def scalacOptions: TaskRef[Seq[String]]

  /** Scala compiler-plugin JARs (from `scalacPluginDeps` and `scalacPluginModuleDeps`, plus the Scala.js and Scala Native plugins where
    * needed), passed to the compiler with `-Xplugin:`.
    */
  def scalacPlugins: TaskRef[Seq[os.Path]]

  /** Compiles the module. Fails when there are compile errors. */
  def compile: TaskRef[CompileResult]

  /** Classpath used to compile the module. */
  def compileClasspath: TaskRef[Seq[os.Path]]

  /** Classpath used to run the module. */
  def runClasspath: TaskRef[Seq[os.Path]]

  /** The main class used by `run`: the configured one, or the only one discovered. */
  def mainClass: TaskRef[Option[String]]

  /** Tests discovered in a test module; run them with [[TaskContext.runTests]]. */
  def testClasses: TaskRef[DiscoveredTests]

  /** The module's JAR. */
  def jar: TaskRef[os.Path]

  /** Maven coordinates the module is published with, if it has `pomSettings`. The artifact id carries the Scala
    * suffix, e.g. `mylib_3`.
    */
  def publishCoordinates: TaskRef[Option[ArtifactCoordinates]]
}

/** Built-in Scala.js tasks.
  *
  * Implemented by Deder, not by plugins: Deder may add tasks to it in any release.
  */
trait ScalaJsTasks {

  /** Fast (development) linking. */
  def fastLinkJs: TaskRef[JsLinkOutput]

  /** Full (optimized) linking. */
  def fullLinkJs: TaskRef[JsLinkOutput]
}

/** Built-in Scala Native tasks.
  *
  * Implemented by Deder, not by plugins: Deder may add tasks to it in any release.
  */
trait ScalaNativeTasks {

  /** Fast (development) linking. */
  def fastNativeLink: TaskRef[NativeLinkOutput]

  /** Full (release) linking. */
  def fullNativeLink: TaskRef[NativeLinkOutput]
}
