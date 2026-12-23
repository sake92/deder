package ba.sake.deder.scalajs.worker

import java.io.InputStream
import java.nio.file.Path
import java.util as ju
import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext}
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Using
import org.scalajs.jsenv.{Input, JSComRun, JSEnv, JSRun, RunConfig}
import org.scalajs.jsenv.nodejs.NodeJSEnv
import org.scalajs.linker.*
import org.scalajs.linker.interface.*
import org.scalajs.logging.{Level, Logger}
import org.scalajs.testing.adapter.{TestAdapter, TestAdapterInitializer}
import sbt.testing.Framework
import ba.sake.deder.scalajs.workerapi.*

/** Loaded by `ScalaJsWorkerLoader` in an isolated classloader next to the resolved Scala.js linker.
  *
  * IMPORTANT: this package must only reference the JDK, the Scala standard library, Scala.js linker/test-adapter/js-envs,
  * `sbt.testing.*` and `ba.sake.deder.scalajs.workerapi`. Any other Deder class is invisible to it at runtime.
  */
final class ScalaJsWorkerImpl extends ScalaJsWorker {

  override def link(req: JsLinkRequest, logger: JsLogger): ju.List[String] = {
    given ExecutionContext = ExecutionContext.global
    val config = req.linkMode match {
      case JsLinkMode.CONFIG => buildLinkerConfig(req)
      case JsLinkMode.FAST =>
        buildLinkerConfig(req)
          .withSourceMap(true)
          .withOptimizer(false)
          .withMinify(false)
          .withSemantics(Semantics.Defaults) // productionMode = false
          .withPrettyPrint(true)
          .withCheckIR(false)
      case JsLinkMode.FULL =>
        buildLinkerConfig(req)
          .withSourceMap(false)
          .withOptimizer(true)
          .withMinify(true)
          .withSemantics(Semantics.Defaults.optimized) // productionMode = true
          .withPrettyPrint(false)
          .withCheckIR(false)
          .withRelativizeSourceMapBase(None)
    }

    val moduleInitializers =
      if req.testModule then
        Seq(
          ModuleInitializer.mainMethod(TestAdapterInitializer.ModuleClassName, TestAdapterInitializer.MainMethodName)
        )
      else req.mainClass.toScala.map(ModuleInitializer.mainMethodWithArgs(_, "main")).toSeq

    val linker = StandardImpl.linker(config)
    val cache = StandardImpl.irFileCache().newCache
    val irFiles = PathIRContainer
      .fromClasspath(req.classPath.asScala.toSeq)
      .flatMap { case (irContainers, _) => cache.cached(irContainers) }
    val output = PathOutputDirectory(req.outputDir)
    val report = Await.result(
      irFiles.flatMap(files => linker.link(files, moduleInitializers, output, WorkerLogger(logger))),
      Duration.Inf
    )
    report.publicModules.map(_.jsFileName).toSeq.asJava
  }

  override def testAdapter(jsFile: Path, moduleKind: JsModuleKind, logger: JsLogger): JsTestAdapter = {
    val input = moduleKind match {
      case JsModuleKind.NO_MODULE       => Input.Script(jsFile)
      case JsModuleKind.ES_MODULE       => Input.ESModule(jsFile)
      case JsModuleKind.COMMONJS_MODULE => Input.CommonJSModule(jsFile)
    }
    val jsEnv = forwardProcessOutput(new NodeJSEnv(NodeJSEnv.Config().withArgs(List("--enable-source-maps"))), logger)
    val config = TestAdapter.Config().withLogger(WorkerLogger(logger))
    val adapter = new TestAdapter(jsEnv, Seq(input), config)
    new JsTestAdapter {
      override def loadFrameworks(frameworkNames: ju.List[ju.List[String]]): ju.List[Framework] =
        adapter
          .loadFrameworks(frameworkNames.asScala.map(_.asScala.toList).toList)
          .map(_.orNull)
          .asJava
      override def close(): Unit = adapter.close()
    }
  }

  private def buildLinkerConfig(req: JsLinkRequest): StandardConfig = {
    val moduleKind = req.moduleKind match {
      case JsModuleKind.NO_MODULE       => ModuleKind.NoModule
      case JsModuleKind.ES_MODULE       => ModuleKind.ESModule
      case JsModuleKind.COMMONJS_MODULE => ModuleKind.CommonJSModule
    }
    val moduleSplitStyle = req.moduleSplitStyle match {
      case JsModuleSplitStyle.FEWEST_MODULES    => ModuleSplitStyle.FewestModules
      case JsModuleSplitStyle.SMALLEST_MODULES  => ModuleSplitStyle.SmallestModules
      case JsModuleSplitStyle.SMALL_MODULES_FOR => ModuleSplitStyle.SmallModulesFor(req.smallModulesFor.asScala.toList)
    }
    val esVersion = req.esVersion match {
      case JsESVersion.ES2015 => ESVersion.ES2015
      case JsESVersion.ES2016 => ESVersion.ES2016
      case JsESVersion.ES2017 => ESVersion.ES2017
      case JsESVersion.ES2018 => ESVersion.ES2018
      case JsESVersion.ES2019 => ESVersion.ES2019
      case JsESVersion.ES2020 => ESVersion.ES2020
      case JsESVersion.ES2021 => ESVersion.ES2021
      case JsESVersion.ES2022 => ESVersion.ES2022
      case JsESVersion.ES2023 => ESVersion.ES2023
      case JsESVersion.ES2024 => ESVersion.ES2024
      case JsESVersion.ES2025 => ESVersion.ES2025
      case JsESVersion.ES2026 => ESVersion.ES2026
    }
    val esFeatures = ESFeatures.Defaults
      .withESVersion(esVersion)
      .withAvoidClasses(req.avoidClasses)
      .withAvoidLetsAndConsts(req.avoidLetsAndConsts)
      .withAllowBigIntsForLongs(req.allowBigIntsForLongs)
      .withUseWebAssembly(req.useWebAssembly)
    val semantics = if req.productionMode then Semantics.Defaults.optimized else Semantics.Defaults

    StandardConfig()
      .withModuleKind(moduleKind)
      .withModuleSplitStyle(moduleSplitStyle)
      .withESFeatures(esFeatures)
      .withSourceMap(req.sourceMap)
      .withOptimizer(req.optimizer)
      .withMinify(req.minify)
      .withSemantics(semantics)
      .withJSHeader(req.jsHeader)
      .withPrettyPrint(req.prettyPrint)
      .withOutputPatterns(OutputPatterns.fromJSFile(req.jsOutputPattern))
      .withCheckIR(req.checkIR)
      .withRelativizeSourceMapBase(req.relativizeSourceMapBase.toScala.map(java.net.URI.create))
      .withBatchMode(req.batchMode)
      .withMaxConcurrentWrites(req.maxConcurrentWrites)
      .withClosureCompiler(false) // intentionally disabled — incompatible with ES modules
  }

  private def forwardProcessOutput(delegate: JSEnv, logger: JsLogger): JSEnv = new JSEnv {
    override val name: String = delegate.name

    override def start(input: Seq[Input], runConfig: RunConfig): JSRun =
      delegate.start(input, withForwardedOutput(runConfig, logger))

    override def startWithCom(input: Seq[Input], runConfig: RunConfig, onMessage: String => Unit): JSComRun =
      delegate.startWithCom(input, withForwardedOutput(runConfig, logger), onMessage)
  }

  private def withForwardedOutput(runConfig: RunConfig, logger: JsLogger): RunConfig =
    runConfig.withOnOutputStream { (stdout, stderr) =>
      stdout.foreach(stream => startForwarding(stream, logger.stdout))
      stderr.foreach(stream => startForwarding(stream, logger.stderr))
    }

  private def startForwarding(stream: InputStream, log: String => Unit): Unit =
    Thread.ofVirtual().name("deder-scalajs-test-output").start(() => drainStream(stream, log))

  private def drainStream(stream: InputStream, log: String => Unit): Unit =
    Using.resource(stream) { in =>
      val line = new StringBuilder
      var nextByte = in.read()
      while nextByte != -1 do
        nextByte.toChar match {
          case '\n' => flushLine(line, log)
          case '\r' =>
          case ch   => line.append(ch)
        }
        nextByte = in.read()
      flushLine(line, log)
    }

  private def flushLine(line: StringBuilder, log: String => Unit): Unit =
    if line.nonEmpty then
      log(line.result())
      line.clear()
}

private final class WorkerLogger(underlying: JsLogger) extends Logger {
  def log(level: Level, message: => String): Unit = level match {
    case Level.Error => underlying.error(message)
    case Level.Warn  => underlying.warn(message)
    case Level.Info  => underlying.info(message)
    case Level.Debug => underlying.debug(message)
  }
  def trace(t: => Throwable): Unit = underlying.trace(t)
}
