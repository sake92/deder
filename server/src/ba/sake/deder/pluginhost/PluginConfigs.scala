package ba.sake.deder.pluginhost

import scala.jdk.CollectionConverters.*
import scala.util.Using
import org.pkl.config.java.mapper.ValueMapperBuilder
import org.pkl.core.{ModuleSource, PObject, ValueRenderers}
import ba.sake.deder.config.PklEvaluators

/** Plugin configs travel from `deder.pkl` to the plugin as the objects Pkl evaluated (`PObject`), not as text. The
  * plugin maps its entry to its own config class by property name, so it gets exactly the values the user wrote. Pkl
  * classes from the plugin's schema module don't get in the way: the user imports it from its URL and the plugin
  * bundles its own copy, which Pkl treats as different classes, but the mapping to Java classes ignores where a class
  * came from.
  */
object PluginConfigs {

  /** The plugin entries of `pklFile` by id. Throws when `pklFile` does not evaluate. */
  def read(pklFile: os.Path): Map[String, PObject] =
    Using.resource(PklEvaluators.builder(Some(pklFile / os.up)).build()) { evaluator =>
      val plugins = evaluator.evaluate(ModuleSource.path(pklFile.toNIO)).getProperty("plugins")
      plugins.asInstanceOf[java.util.List[?]].asScala.toSeq.collect { case obj: PObject =>
        obj.getProperty("id").toString -> obj
      }.toMap
    }

  /** Maps a plugin entry to `clazz`, usually the class generated from the plugin's schema module. */
  def map[T](pluginObject: PObject, clazz: Class[T]): T =
    ValueMapperBuilder.preconfigured().build().map(pluginObject, clazz)

  /** The entry's `config` as Pkl text: `config = ...`. */
  def configText(pluginObject: PObject): String = {
    val writer = java.io.StringWriter()
    writer.write("config = ")
    ValueRenderers.pcf(writer, "  ", false, false).renderValue(pluginObject.getProperty("config"))
    writer.toString
  }
}
