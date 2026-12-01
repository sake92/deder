package ba.sake.deder.plugin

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

val DederPluginApiClass = classOf[DederPluginApi]

trait PluginLoaderApi {
  def load(loadedPlugins: Seq[LoadedPlugin], pklFile: os.Path, dederProject: DederProject): PluginsLoadResult
}

class PluginLoader(
    coreTasksApi: CoreTasksApi,
    scalaJsTasksApi: ScalaJsTasksApi,
    scalaNativeTasksApi: ScalaNativeTasksApi,
    dependencyResolver: DependencyResolverApi,
    internals: DederProjectInternals,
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

    // Step 1: Serialize all plugin configs (keep config order, so task-name conflicts resolve deterministically)
    val serialized: Seq[(String, (String, Seq[String]))] = pluginConfigs.flatMap { cfg =>
      serializePluginConfig(pklFile, cfg.id) match {
        case Left(err) =>
          val errMsg = s"Failed to serialize plugin config for '${cfg.id}': $err"
          logger.warn(s"$errMsg. Skipping plugin.")
          errors += PluginError(cfg.id, errMsg)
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
      val pluginDeps = rawDeps.map(depStr => Dependency.make(depStr, scalaVer))
      val pluginJarPaths = dependencyResolver.fetchFiles(pluginDeps, None)
      loadPluginFromPaths(
        pluginId = pluginId,
        configText = configText,
        deps = rawDeps,
        pluginJarPaths = pluginJarPaths,
        dederProject = dederProject
      ) match {
        case Left(err) =>
          val errMsg = s"Failed to load plugin '$pluginId': $err"
          logger.warn(s"$errMsg. Skipping plugin.")
          errors += PluginError(pluginId, errMsg)
          None
        case Right(loadedPlugin) =>
          taskNameConflicts(loadedPlugin.tasks, acceptedTasks.toSeq) match {
            case Seq() =>
              acceptedTasks ++= loadedPlugin.tasks.map(t =>
                (t.name, t.supportedModuleTypes, s"a task from plugin '$pluginId'")
              )
              Some(loadedPlugin)
            case conflicts =>
              val errMsg = s"Plugin '$pluginId' has conflicting task names: ${conflicts.mkString("; ")}"
              logger.warn(s"$errMsg. Skipping plugin.")
              errors += PluginError(pluginId, errMsg)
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
      val msg = s"Failed to serialize plugin config for id='$pluginId': ${e.getMessage}"
      logger.warn(msg, e)
      Left(msg)
  }

  private def loadPluginFromPaths(
      pluginId: String,
      configText: String,
      deps: Seq[String],
      pluginJarPaths: Seq[os.Path],
      dederProject: DederProject
  ): Either[String, LoadedPlugin] = {
    val pluginUrls = pluginJarPaths.map(_.toIO.toURI.toURL).toArray
    val pluginClassLoader = new URLClassLoader(pluginUrls, getClass.getClassLoader)

    try {
      val serviceLoader = java.util.ServiceLoader.load(DederPluginApiClass, pluginClassLoader)
      val impls = serviceLoader.iterator().asScala.toSeq
      val matchingImpl = impls.find(_.id == pluginId)
      matchingImpl match {
        case Some(plugin) =>
          logger.debug(s"Loaded plugin '$pluginId'")
          logger.debug(s"Plugin config Pkl text: $configText")
          val params = PluginInitParams(configText, coreTasksApi, scalaJsTasksApi, scalaNativeTasksApi, internals, internals.asInstanceOf[TaskInvokerApi], tasksRegistryApi, dederProject)
          plugin.init(params) match {
            case Left(err) =>
              logger.warn(s"Failed to init plugin '$pluginId': $err")
              Try(plugin.close())
              closeClassLoaderQuietly(pluginClassLoader)
              Left(s"Failed to init plugin '$pluginId': $err")
            case Right(tasks) =>
              logger.debug(s"Plugin '$pluginId' contributed ${tasks.size} tasks: ${tasks.map(_.name).mkString(", ")}")
              Right(LoadedPlugin(plugin, configText, deps, tasks, pluginClassLoader))
          }
        case None =>
          closeClassLoaderQuietly(pluginClassLoader)
          Left(
            s"No DederPluginApi implementation found for id='$pluginId'. " +
              s"Available: ${impls.map(_.id).mkString(", ")}"
          )
      }
    } catch {
      case NonFatal(e) =>
        closeClassLoaderQuietly(pluginClassLoader)
        val msg = s"Failed to load plugin '$pluginId'"
        logger.error(msg, e)
        Left(msg)
      // NonFatal(_) doesnt cover these class loading errors:
      case e: java.util.ServiceConfigurationError =>
        closeClassLoaderQuietly(pluginClassLoader)
        val msg = s"Failed to load plugin '$pluginId'"
        logger.error(msg, e)
        Left(msg)
      case e: LinkageError =>
        closeClassLoaderQuietly(pluginClassLoader)
        val msg = s"Failed to load plugin '$pluginId'"
        logger.error(msg, e)
        Left(msg)
    }
  }

}

case class PluginError(pluginId: String, error: String)

case class LoadedPlugin(
    plugin: DederPluginApi,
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
