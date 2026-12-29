package ba.sake.deder.config

import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import scala.util.Using
import scala.jdk.CollectionConverters.*
import org.pkl.config.java.ConfigEvaluator
import org.pkl.config.java.mapper.ConversionException
import org.pkl.core.{EvaluatorBuilder, ModuleSource, OutputFormat, PklException}
import org.pkl.core.module.{ModuleKey, ModuleKeyFactory}
import ba.sake.deder.config.DederProject
import ba.sake.deder.{DederGlobals, GraphUtils}
import org.jgrapht.graph.{DefaultDirectedGraph, DefaultEdge}
import org.pkl.config.java.ConfigEvaluatorBuilder

class ConfigParser(writeJson: Boolean) {
  ConfigParser.preloadPklClasses


  def parse(configFile: os.Path): Either[String, DederProject] =
    parse(ModuleSource.file(configFile.toIO), Some(configFile / os.up))

  def parse(moduleSource: ModuleSource, projectDir: Option[os.Path] = None): Either[String, DederProject] =
    withEvaluator(projectDir, PklEvaluators.configBuilder(projectDir))(evaluate(_, moduleSource, projectDir))

  /** Like [[parse]], but also returns the local `.pkl` files the config was loaded from: `configFile` plus every `file:`
    * module it amends/imports, transitively. Recorded even when evaluation fails, so that fixing an error in an imported
    * file can trigger a reload.
    */
  def parseTrackingFiles(configFile: os.Path): (Either[String, DederProject], Set[os.Path]) = {
    val files = ConcurrentHashMap.newKeySet[os.Path]()
    val projectDir = configFile / os.up
    val result = withEvaluator(Some(projectDir), {
      val builder = PklEvaluators.configBuilder(Some(projectDir))
      val evaluatorBuilder = builder.getEvaluatorBuilder
      evaluatorBuilder.setModuleKeyFactories(
        evaluatorBuilder.getModuleKeyFactories.asScala.map(recordingFileModules(_, files)).asJava
      )
      builder
    })(evaluate(_, ModuleSource.file(configFile.toIO), Some(projectDir)))
    // the Pkl project files even when missing, so creating PklProject reloads too
    val pklProjectFiles = Set(projectDir / PklEvaluators.ProjectFileName, projectDir / PklEvaluators.DepsFileName)
    (result, files.asScala.toSet ++ Set(configFile) ++ pklProjectFiles)
  }

  /** Builds the evaluator (which loads and resolves the Pkl project) and checks the resolved dependencies first. */
  private def withEvaluator(projectDir: Option[os.Path], builder: => ConfigEvaluatorBuilder)(
      run: ConfigEvaluator => Either[String, DederProject]
  ): Either[String, DederProject] =
    try {
      val b = builder
      val problems = projectDir.toSeq.flatMap(PklProjectChecks.check(_, Option(DederGlobals.version)))
      if problems.nonEmpty then Left(problems.mkString("\n"))
      else Using.resource(b.build)(run)
    } catch {
      case e: PklException => Left(s"Failed to load the Pkl project (PklProject): ${e.getMessage}")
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

  private def evaluate(
      configEvaluator: ConfigEvaluator,
      moduleSource: ModuleSource,
      projectDir: Option[os.Path]
  ): Either[String, DederProject] = try {
    locally {
      val config = configEvaluator.evaluate(moduleSource)
      val dederProject = config.as(classOf[DederProject])
      val moduleIds = dederProject.modules.asScala.map(_.id)
      val diff = moduleIds.diff(moduleIds.distinct)
      if diff.nonEmpty then Left(s"Duplicate module ids found: ${diff.distinct.mkString(", ")}")
      else
        Right {
          if writeJson then
            Using.resource(PklEvaluators.builder(projectDir).setOutputFormat(OutputFormat.JSON).build) { evaluator =>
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
      Left(s"Failed to parse config file: ${pklException.getMessage}${PklErrorHints.hint(pklException, projectDir)}")
    case e: Throwable if causedByStackOverflow(e) =>
      // e.g. a moduleDeps cycle makes the config an infinite object graph, converting it to Java never ends
      val reason = findModuleDepsCycle(moduleSource, projectDir) match {
        case Some(cycle) => s"Cyclic module dependencies (in moduleDeps, javacAnnotationProcessorModuleDeps, scalacPluginModuleDeps or managedModules): ${cycle.mkString(" -> ")}"
        case None        => "infinite recursion while evaluating the config (StackOverflowError)"
      }
      Left(s"Failed to parse config file: $reason")
    case e: ConversionException =>
      // the Pkl evaluated fine, but doesn't fit the server's config classes
      val serverVersion = Option(DederGlobals.version).filter(_.nonEmpty).getOrElse("unknown")
      Left(
        s"""Failed to parse config file: it does not match the config schema of this Deder server (version $serverVersion).
           |Check that PklProject depends on `deder/config` of the same Deder version as the server.
           |If you just changed the version, run 'deder shutdown' so the next command starts the new server.
           |${e.getMessage}""".stripMargin
      )
  }

  private def causedByStackOverflow(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(20).exists(_.isInstanceOf[StackOverflowError])

  /** Evaluates only module ids and the ids of modules they depend on, also as annotation processors, compiler plugins or in a BOM (finite even when modules form a cycle) and returns the first
    * cycle found, e.g. Seq("a", "b", "a").
    */
  private[config] def findModuleDepsCycle(
      moduleSource: ModuleSource,
      projectDir: Option[os.Path] = None
  ): Option[Seq[String]] = try {
    val expr =
      """modules.toList().map((m) ->
        |  let (processors = if (m is JavaModule) m.javacAnnotationProcessorModuleDeps.toList() else List())
        |  let (plugins = if (m is ScalaModule) m.scalacPluginModuleDeps.toList() else List())
        |  let (managed = if (m is BomModule) m.managedModules.toList() else List())
        |    m.id + "=" + (m.moduleDeps.toList() + processors + plugins + managed).map((d) -> d.id).join(",")
        |).join("\n")""".stripMargin
    val text = Using.resource(PklEvaluators.builder(projectDir).build())(_.evaluateExpressionString(moduleSource, expr))
    val deps: Seq[(String, Seq[String])] = text.linesIterator.filter(_.nonEmpty).toSeq.map { line =>
      val (id, rest) = line.splitAt(line.lastIndexOf('='))
      id -> rest.drop(1).split(',').toSeq.filter(_.nonEmpty)
    }
    val graph = new DefaultDirectedGraph[String, DefaultEdge](classOf[DefaultEdge]) // allows self-loops (a -> a)
    deps.foreach((id, _) => graph.addVertex(id))
    deps.foreach { (id, depIds) =>
      depIds.foreach { depId =>
        graph.addVertex(depId)
        graph.addEdge(id, depId)
      }
    }
    GraphUtils.findCycle(graph)
  } catch {
    case _: Exception | _: StackOverflowError => None
  }
}

object ConfigParser {

  /** Pkl reports deep recursion in config code by creating a VmStackOverflowException, but that class is loaded lazily,
    * i.e. while the stack is already exhausted. Its initialization then fails and the JVM marks it unusable forever,
    * so Pkl throws NoClassDefFoundError instead of a proper error. Initialize it upfront, with plenty of stack.
    */
  private lazy val preloadPklClasses: Unit =
    try Class.forName("org.pkl.core.runtime.VmStackOverflowException", true, getClass.getClassLoader)
    catch { case _: ClassNotFoundException => () }
}
