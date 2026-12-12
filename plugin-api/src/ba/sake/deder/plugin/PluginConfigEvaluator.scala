package ba.sake.deder.plugin

import scala.jdk.CollectionConverters.*
import scala.util.Using
import org.pkl.config.java.ConfigEvaluatorBuilder
import org.pkl.core.ModuleSource
import org.pkl.core.module.ModuleKeyFactories
import org.pkl.core.resource.ResourceReaders

/** Evaluates a plugin's config the same way [[PluginContext.evaluateConfig]] does. Useful in plugin tests, to turn
  * config text into the typed config class:
  * {{{
  * val config = PluginConfigEvaluator.evaluate("MyPlugin.pkl", "config { enabled = true }", classOf[MyPlugin])
  * }}}
  */
object PluginConfigEvaluator {

  /** Amends `modulePath` (a Pkl module on the classpath of `clazz`, usually bundled in the plugin JAR) with
    * `configText`, and converts the result to `clazz`.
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
}
