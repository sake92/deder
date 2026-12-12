package ba.sake.deder.pluginhost

import java.net.URLClassLoader
import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.*
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.config.DederPlugins.DederPlugin
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}

val DederPluginClass = classOf[ba.sake.deder.plugin.DederPlugin]

trait PluginLoaderApi {
  def load(loadedPlugins: Seq[LoadedPlugin], pklFile: os.Path, dederProject: DederProject): PluginsLoadResult
}

class PluginLoader(
    services: PluginHostServices,
    dependencyResolver: DependencyResolverApi,
    tasksRegistryApi: TasksRegistryApi
) extends PluginLoaderApi,
      StrictLogging {

  private val scalaVer = "3.9.0" // deder Scala LTS version

  override def load(
      loadedPlugins: Seq[LoadedPlugin],
      pklFile: os.Path,
      dederProject: DederProject
  ): PluginsLoadResult = {
    val pluginConfigs = dederProject.plugins.asScala.toSeq
    loadConfiguredPlugins(loadedPlugins, pluginConfigs, pklFile, dederProject)
  }

  private def loadConfiguredPlugins(
      loadedPlugins: Seq[LoadedPlugin],
      pluginConfigs: Seq[DederPlugin],
      pklFile: os.Path,
      dederProject: DederProject
  ): PluginsLoadResult = {
    val errors = scala.collection.mutable.ArrayBuffer.empty[PluginError]
    // Error messages describe only the cause: `deder plugins` and the exec warning already show the plugin id.
    def rejectPlugin(pluginId: String, error: String): Unit = {
      logger.warn(s"Plugin '$pluginId' not loaded: $error")
      errors += PluginError(pluginId, error)
    }

    // Step 1: Serialize all plugin configs (keep config order, so task-name conflicts resolve deterministically)
    val serialized: Seq[(String, (String, Seq[String]))] = pluginConfigs.flatMap { cfg =>
      serializePluginConfig(pklFile, cfg.id) match {
        case Left(err) =>
          rejectPlugin(cfg.id, s"invalid plugin config: $err")
          None
        case Right(configText) =>
          val rawDeps = cfg.deps.asScala.toSeq
          Some(cfg.id -> (configText, rawDeps))
      }
    }

    // Step 2: Close all existing plugins — reload everything so plugins see fresh DederProject
    loadedPlugins.foreach { loadedPlugin =>
      Try(loadedPlugin.plugin.close())
      closeClassLoaderQuietly(loadedPlugin.classLoader)
    }

    // Step 3: Load all configured plugins.
    // Task names must be unique per module type: a plugin whose task clashes with a built-in task
    // or with a task of an earlier plugin is rejected (instead of failing the whole project load).
    val acceptedTasks = scala.collection.mutable.ArrayBuffer.empty[(String, Set[ModuleType], String)]
    acceptedTasks ++= tasksRegistryApi.allTasks.map(t => (t.name, t.supportedModuleTypes.toSet, "a built-in task"))
    val toLoad = serialized.flatMap { case (pluginId, (configText, rawDeps)) =>
      val loaded = for {
        pluginJarPaths <- resolvePluginJars(pluginId, rawDeps)
        plugin <- loadPluginFromPaths(
          pluginId = pluginId,
          configText = configText,
          deps = rawDeps,
          pluginJarPaths = pluginJarPaths,
          dederProject = dederProject
        )
      } yield plugin
      loaded match {
        case Left(err) =>
          rejectPlugin(pluginId, err)
          None
        case Right(loadedPlugin) =>
          taskNameConflicts(loadedPlugin.tasks, acceptedTasks.toSeq) match {
            case Seq() =>
              acceptedTasks ++= loadedPlugin.tasks.map(t =>
                (t.name, t.supportedModuleTypes, s"a task from plugin '$pluginId'")
              )
              Some(loadedPlugin)
            case conflicts =>
              rejectPlugin(pluginId, s"conflicting task names: ${conflicts.mkString("; ")}")
              Try(loadedPlugin.plugin.close())
              loadedPlugin.closeClassLoader()
              None
          }
      }
    }

    PluginsLoadResult(toLoad, errors.toSeq)
  }

  /** Two tasks clash when they have the same name and their module types overlap (empty = all types). */
  private def taskNameConflicts(
      pluginTasks: Seq[AbstractTask[?]],
      existing: Seq[(String, Set[ModuleType], String)]
  ): Seq[String] = {
    def overlaps(a: Set[ModuleType], b: Set[ModuleType]) = a.isEmpty || b.isEmpty || a.exists(b.contains)
    val blank = pluginTasks.filter(_.name.isBlank).map(_ => "task name must not be blank")
    val withinPlugin = pluginTasks.combinations(2).collect {
      case Seq(a, b) if a.name == b.name && overlaps(a.supportedModuleTypes, b.supportedModuleTypes) =>
        s"task '${a.name}' is defined more than once"
    }
    val withExisting = for {
      t <- pluginTasks
      (name, types, owner) <- existing
      if t.name == name && overlaps(t.supportedModuleTypes, types)
    } yield s"task '${t.name}' clashes with $owner"
    (blank ++ withinPlugin ++ withExisting).distinct
  }

  /** Serialize a single plugin config as JSON via Pkl's evaluator with OutputFormat.JSON. The plugin can re-evaluate
    * this JSON via Pkl (since Pkl is a JSON superset) to get a typed config object.
    */
  private def serializePluginConfig(pklFile: os.Path, pluginId: String): Either[String, String] = try {
    val snippet =
      s"""
         |import "${pklFile.toIO.toURI}" as cfg
         |
         |output {
         |  value = cfg.plugins.toList()
         |            .filter((it) -> it.id == "$pluginId")
         |            .first
         |            .toMap()
         |  .filter((key, _) -> key == "config")
         |  .toDynamic()
         |}
         |""".stripMargin
    val evaluator = org.pkl.core.EvaluatorBuilder
      .preconfigured()
      .setOutputFormat(org.pkl.core.OutputFormat.PCF)
      .build()
    val res = evaluator.evaluateOutputText(org.pkl.core.ModuleSource.text(snippet))
    Right(res)
  } catch {
    case e: Exception =>
      logger.warn(s"Failed to serialize config of plugin '$pluginId'", e)
      Left(firstLine(e))
  }

  private def loadPluginFromPaths(
      pluginId: String,
      configText: String,
      deps: Seq[String],
      pluginJarPaths: Seq[os.Path],
      dederProject: DederProject
  ): Either[String, LoadedPlugin] = {
    val pluginUrls = pluginJarPaths.map(_.toIO.toURI.toURL).toArray
    val pluginClassLoader = new URLClassLoader(pluginUrls, PluginParentClassLoader.create())

    try {
      val serviceLoader = java.util.ServiceLoader.load(DederPluginClass, pluginClassLoader)
      val impls = serviceLoader.iterator().asScala.toSeq
      val matchingImpl = impls.find(_.id == pluginId)
      matchingImpl match {
        case Some(plugin) =>
          logger.debug(s"Loaded plugin '$pluginId'")
          logger.debug(s"Plugin config Pkl text: $configText")
          val ctx = PluginContextImpl(
            pluginId,
            configText,
            pluginClassLoader,
            dederProject,
            DederGlobals.projectRootDir,
            services
          )
          plugin.init(ctx).flatMap(convertTasks(pluginId, _)) match {
            case Left(err) =>
              Try(plugin.close())
              closeClassLoaderQuietly(pluginClassLoader)
              Left(s"init failed: $err")
            case Right(tasks) =>
              logger.debug(s"Plugin '$pluginId' contributed ${tasks.size} tasks: ${tasks.map(_.name).mkString(", ")}")
              Right(LoadedPlugin(plugin, configText, deps, tasks, pluginClassLoader))
          }
        case None =>
          closeClassLoaderQuietly(pluginClassLoader)
          val available = if impls.isEmpty then "none" else impls.map(_.id).mkString(", ")
          Left(s"no ba.sake.deder.plugin.DederPlugin implementation with this id in the plugin deps (available: $available)")
      }
    } catch {
      // NonFatal(_) doesnt cover these class loading errors:
      case e @ (NonFatal(_) | _: java.util.ServiceConfigurationError | _: LinkageError) =>
        closeClassLoaderQuietly(pluginClassLoader)
        logger.error(s"Failed to load plugin '$pluginId'", e)
        Left(s"failed to load plugin classes: ${firstLine(e)}")
    }
  }

  /** Converts the plugin's tasks to internal tasks; an invalid task (e.g. a dependency that is not a Deder task)
    * rejects the plugin.
    */
  private def convertTasks(
      pluginId: String,
      tasks: Seq[ba.sake.deder.plugin.PluginTask[?]]
  ): Either[String, Seq[AbstractTask[?]]] =
    try {
      val converter = PluginTaskConverter(pluginId)
      Right(tasks.map(converter.convert))
    } catch case e: IllegalArgumentException => Left(e.getMessage)

  private def resolvePluginJars(pluginId: String, rawDeps: Seq[String]): Either[String, Seq[os.Path]] =
    try Right(dependencyResolver.fetchFiles(rawDeps.map(depStr => Dependency.make(depStr, scalaVer)), None))
    catch {
      case NonFatal(e) =>
        logger.warn(s"Failed to resolve deps of plugin '$pluginId'", e)
        Left(s"failed to resolve plugin deps: ${firstLine(e)}")
    }

  private def firstLine(e: Throwable): String =
    Option(e.getMessage).flatMap(_.linesIterator.nextOption()).getOrElse(e.getClass.getSimpleName)

}

case class PluginError(pluginId: String, error: String)

case class LoadedPlugin(
    plugin: ba.sake.deder.plugin.DederPlugin,
    configText: String,
    deps: Seq[String],
    tasks: Seq[AbstractTask[?]],
    classLoader: URLClassLoader
) {
  def closeClassLoader(): Unit =
    closeClassLoaderQuietly(classLoader)
}

case class PluginsLoadResult(
    loadedPlugins: Seq[LoadedPlugin],
    errors: Seq[PluginError]
)

private def closeClassLoaderQuietly(pluginClassLoader: URLClassLoader): Unit =
  try pluginClassLoader.close()
  catch case NonFatal(_) => ()
