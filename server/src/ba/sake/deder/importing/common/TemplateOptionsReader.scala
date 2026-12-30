package ba.sake.deder.importing.common

import scala.jdk.CollectionConverters.*
import ba.sake.deder.config.DederTpolecat
import ba.sake.deder.config.DederTypelevel
import scala.util.Using
import org.pkl.config.java.ConfigEvaluatorBuilder
import org.pkl.core.ModuleSource

/** Template default scalacOptions, transcribed from `DederTpolecat.pkl` and `DederTypelevel.pkl`.
  *
  * These are literal constants (not loaded from Pkl at runtime) so the renderer can diff against them without requiring
  * Pkl modulepath resolution on the classpath. When the template `.pkl` files are updated, these constants must be
  * synced manually.
  */
object TemplateOptionsReader {

  private val tpolecat = evalPklConfig(
    classOf[DederTpolecat],
    s"""amends "modulepath:/ba/sake/deder/config/DederTpolecat.pkl" """
  )

  private val typelevel = evalPklConfig(
    classOf[DederTypelevel],
    s"""amends "modulepath:/ba/sake/deder/config/DederTypelevel.pkl" """
  )

  /** Returns the tpolecat scalacOptions for the given Scala version, without fatal warnings. */
  def tpolecatScalacOptions(scalaVersion: String): Seq[String] =
    scalaVersion match {
      case v if v.startsWith("2.12") => tpolecat.tpolecatScala212Dev.scalacOptions.asScala.toSeq
      case v if v.startsWith("2.13") => tpolecat.tpolecatScala213Dev.scalacOptions.asScala.toSeq
      case _                         => tpolecat.tpolecatScala3Dev.scalacOptions.asScala.toSeq
    }

  /** Returns the default typelevel scalacOptions for the given Scala version. */
  def typelevelScalacOptions(scalaVersion: String): Seq[String] =
    scalaVersion match {
      case v if v.startsWith("2.12") => typelevel.typelevelScala212.scalacOptions.asScala.toSeq
      case v if v.startsWith("2.13") => typelevel.typelevelScala213.scalacOptions.asScala.toSeq
      case _                         => typelevel.typelevelScala3.scalacOptions.asScala.toSeq
    }

  private def evalPklConfig[T](clazz: Class[T], moduleText: String) = {
    Using.resource(ConfigEvaluatorBuilder.preconfigured().build()) { evaluator =>
      evaluator.evaluate(ModuleSource.text(moduleText)).as(clazz)
    }
  }
}
