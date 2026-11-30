package ba.sake.deder.scalanative.worker

import java.nio.file.Path
import java.util as ju
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.concurrent.ExecutionContext
import scala.scalanative.build.*
import scala.scalanative.testinterface.adapter.TestAdapter
import scala.scalanative.util.Scope
import sbt.testing.Framework
import ba.sake.deder.scalanative.workerapi.*

/** Loaded by `ScalaNativeWorkerLoader` in an isolated classloader next to the resolved Scala Native `tools`.
  *
  * IMPORTANT: this package must only reference the JDK, the Scala standard library, Scala Native tools/test-runner,
  * `sbt.testing.*` and `ba.sake.deder.scalanative.workerapi`. Any other Deder class is invisible to it at runtime.
  */
final class ScalaNativeWorkerImpl extends ScalaNativeWorker {

  override def link(req: NativeLinkRequest): Path = Scope { implicit scope =>
    given ExecutionContext = ExecutionContext.global
    val nativeConfig = NativeConfig.empty
      .withGC(GC(req.gc))
      .withMode(Mode(req.mode))
      .withMultithreading(enabled = req.multithreading)
      .withLTO(LTO(req.lto))
      .withEmbedResources(req.embedResources)
      .withLinkStubs(req.linkStubs)
      .withCheck(req.check)
      .withCheckFatalWarnings(req.checkFatalWarnings)
      .withOptimize(req.optimize)
      .withClang(Discover.clang())
      .withClangPP(Discover.clangpp())
      .withLinkingOptions(Discover.linkingOptions() ++ req.extraLinkingOptions.asScala)
      .withCompileOptions(Discover.compileOptions() ++ req.extraCompileOptions.asScala)
      .withCOptions(req.cOptions.asScala.toSeq)
      .withCppOptions(req.cppOptions.asScala.toSeq)
      .withResourceIncludePatterns(req.resourceIncludePatterns.asScala.toSeq)
      .withResourceExcludePatterns(req.resourceExcludePatterns.asScala.toSeq)
    val nativeConfigWithTriple = req.targetTriple.toScala.fold(nativeConfig)(nativeConfig.withTargetTriple)

    val config = Config.empty
      .withCompilerConfig(nativeConfigWithTriple)
      .withClassPath(req.classPath.asScala.toSeq)
      .withModuleName(req.moduleName)
      .withMainClass(req.mainClass.toScala)
      .withBaseDir(req.outputDir)

    Build.buildCachedAwait(config)
  }

  override def testAdapter(binaryFile: Path, logger: NativeLogger): NativeTestAdapter = {
    val config = TestAdapter.Config()
      .withBinaryFile(binaryFile.toFile)
      .withLogger(WorkerLogger(logger))
    val adapter = new TestAdapter(config)
    new NativeTestAdapter {
      override def loadFrameworks(frameworkNames: ju.List[ju.List[String]]): ju.List[Framework] =
        adapter
          .loadFrameworks(frameworkNames.asScala.map(_.asScala.toList).toList)
          .map(_.orNull)
          .asJava
      override def close(): Unit = adapter.close()
    }
  }
}

private final class WorkerLogger(underlying: NativeLogger) extends Logger {
  def trace(t: Throwable): Unit = underlying.trace(t)
  def debug(msg: String): Unit = underlying.debug(msg)
  def info(msg: String): Unit = underlying.info(msg)
  def warn(msg: String): Unit = underlying.warn(msg)
  def error(msg: String): Unit = underlying.error(msg)
}
