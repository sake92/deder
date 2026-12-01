package ba.sake.deder.config

import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import scala.util.Using
import scala.jdk.CollectionConverters.*
import org.pkl.config.java.ConfigEvaluator
import org.pkl.core.{EvaluatorBuilder, ModuleSource, OutputFormat, PklException}
import org.pkl.core.module.{ModuleKey, ModuleKeyFactory}
import ba.sake.deder.config.DederProject
import ba.sake.deder.DederGlobals
import org.pkl.config.java.ConfigEvaluatorBuilder

class ConfigParser(writeJson: Boolean) {

  def parse(configFile: os.Path): Either[String, DederProject] =
    parse(ModuleSource.file(configFile.toIO))

  def parse(moduleSource: ModuleSource): Either[String, DederProject] =
    Using.resource(ConfigEvaluator.preconfigured)(evaluate(_, moduleSource))

  /** Like [[parse]], but also returns the local `.pkl` files the config was loaded from: `configFile` plus every `file:`
    * module it amends/imports, transitively. Recorded even when evaluation fails, so that fixing an error in an imported
    * file can trigger a reload.
    */
  def parseTrackingFiles(configFile: os.Path): (Either[String, DederProject], Set[os.Path]) = {
    val files = ConcurrentHashMap.newKeySet[os.Path]()
    val builder = ConfigEvaluatorBuilder.preconfigured()
    val evaluatorBuilder = builder.getEvaluatorBuilder
    evaluatorBuilder.setModuleKeyFactories(
      evaluatorBuilder.getModuleKeyFactories.asScala.map(recordingFileModules(_, files)).asJava
    )
    val result = Using.resource(builder.build)(evaluate(_, ModuleSource.file(configFile.toIO)))
    (result, files.asScala.toSet + configFile)
  }

  private def recordingFileModules(factory: ModuleKeyFactory, files: java.util.Set[os.Path]): ModuleKeyFactory =
    new ModuleKeyFactory {
      override def create(uri: URI): java.util.Optional[ModuleKey] = {
        val key = factory.create(uri)
        if key.isPresent && uri.getScheme == "file" then files.add(os.Path(java.nio.file.Paths.get(uri)))
        key
      }
      override def close(): Unit = factory.close()
    }

  private def evaluate(configEvaluator: ConfigEvaluator, moduleSource: ModuleSource): Either[String, DederProject] = try {
    locally {
      val config = configEvaluator.evaluate(moduleSource)
      val dederProject = config.as(classOf[DederProject])
      val moduleIds = dederProject.modules.asScala.map(_.id)
      val diff = moduleIds.diff(moduleIds.distinct)
      if diff.nonEmpty then Left(s"Duplicate module ids found: ${diff.distinct.mkString(", ")}")
      else
        Right {
          if writeJson then
            Using.resource(EvaluatorBuilder.preconfigured.setOutputFormat(OutputFormat.JSON).build) { evaluator =>
              val text = evaluator.evaluateOutputText(moduleSource)
              val jsonFile = DederGlobals.projectRootDir / ".deder/out/project.json"
              os.makeDir.all(jsonFile / os.up)
              os.write.over(jsonFile, text) // useful for debugging
            }
          dederProject
        }
    }
  } catch {
    case pklException: PklException =>
      Left(s"Failed to parse config file: ${pklException.getMessage}")
  }
}
