package ba.sake.deder.plugin

import scala.jdk.CollectionConverters.*
import scala.util.Using
import org.pkl.config.java.ConfigEvaluatorBuilder
import org.pkl.core.{ModuleSource, SecurityManagers}
import org.pkl.core.http.HttpClient
import org.pkl.core.packages.PackageResolver
import org.pkl.core.project.{Project, ProjectDependenciesResolver}
import org.pkl.core.module.ModuleKeyFactories
import org.pkl.core.resource.ResourceReaders

/** Turns config text into the typed config class, by amending the plugin's schema module with it.
  * Useful in plugin tests:
  * {{{
  * val config = PluginConfigEvaluator.evaluate(os.pwd / "pkl/MyPlugin.pkl", "config { enabled = true }", classOf[MyPlugin])
  * }}}
  */
object PluginConfigEvaluator {

  /** Amends `modulePath` (a Pkl module on the classpath of `clazz`, usually bundled in the plugin JAR) with
    * `configText`, and converts the result to `clazz`. Only for schemas without `@deder/...` imports: a module on the
    * classpath is outside any Pkl project. Use the `schemaFile` overload for those.
    */
  def evaluate[T](modulePath: String, configText: String, clazz: Class[T]): T = {
    val classLoader = clazz.getClassLoader
    val evaluatorBuilder = ConfigEvaluatorBuilder.preconfigured()
    val underlyingBuilder = evaluatorBuilder.getEvaluatorBuilder()
    val moduleKeyFactories =
      (ModuleKeyFactories.classPath(classLoader) +: underlyingBuilder.getModuleKeyFactories().asScala.toSeq).distinct
    underlyingBuilder.setModuleKeyFactories(moduleKeyFactories.asJava)
    val resourceReaders =
      (ResourceReaders.classPath(classLoader) +: underlyingBuilder.getResourceReaders().asScala.toSeq).distinct
    underlyingBuilder.setResourceReaders(resourceReaders.asJava)

    val moduleText =
      s"""|amends "modulepath:/$modulePath"
          |
          |$configText
          |""".stripMargin

    Using.resource(evaluatorBuilder.build()) { evaluator =>
      evaluator.evaluate(ModuleSource.text(moduleText)).as(clazz)
    }
  }

  /** Amends `schemaFile` (a plugin's schema module in a Pkl project, e.g. `pkl/MyPlugin.pkl` next to a `PklProject`)
    * with `configText`, and converts the result to `clazz`. The enclosing Pkl project is applied, so the schema can
    * import its dependencies as `@deder/...`. A missing `PklProject.deps.json` is resolved, like `pkl project resolve`.
    * Packages are read from Deder's package cache, `~/.deder/cache/pkl`.
    */
  def evaluate[T](schemaFile: os.Path, configText: String, clazz: Class[T]): T = {
    val projectFile = Iterator
      .iterate(schemaFile / os.up)(_ / os.up)
      .takeWhile(_.segmentCount > 0)
      .map(_ / "PklProject")
      .find(os.exists)
      .getOrElse(throw IllegalArgumentException(s"No PklProject found in $schemaFile or its parent directories"))
    val evaluatorBuilder = ConfigEvaluatorBuilder.preconfigured()
    val cacheDir = Option(System.getProperty("deder.pklCacheDir")).map(os.Path(_))
      .getOrElse(os.home / ".deder" / "cache" / "pkl")
    val project = Project.loadFromPath(projectFile.toNIO)
    val depsFile = projectFile / os.up / "PklProject.deps.json"
    if !os.exists(depsFile) then resolve(project, depsFile, cacheDir)
    evaluatorBuilder.getEvaluatorBuilder
      .applyFromProject(project)
      .setModuleCacheDir(cacheDir.toNIO)

    val moduleText =
      s"""|amends "${schemaFile.last}"
          |
          |$configText
          |""".stripMargin
    // located next to the schema, so it belongs to the same Pkl project
    val moduleUri = (schemaFile / os.up / s"${schemaFile.last}.config-test.pkl").toNIO.toUri
    Using.resource(evaluatorBuilder.build()) { evaluator =>
      evaluator.evaluate(ModuleSource.create(moduleUri, moduleText)).as(clazz)
    }
  }

  private def resolve(project: Project, depsFile: os.Path, cacheDir: os.Path): Unit = {
    val securityManager = SecurityManagers.standard(
      SecurityManagers.defaultAllowedModules,
      SecurityManagers.defaultAllowedResources,
      SecurityManagers.defaultTrustLevels,
      project.getProjectDir
    )
    Using.resource(PackageResolver.getInstance(securityManager, HttpClient.builder().buildLazily(), cacheDir.toNIO)) {
      resolver =>
        val deps = ProjectDependenciesResolver(project, resolver, java.io.StringWriter()).resolve()
        Using.resource(os.write.outputStream(depsFile))(deps.writeTo)
    }
  }
}
