package ba.sake.deder.zinc

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.Optional
import java.util.zip.GZIPInputStream
import javax.tools.ToolProvider
import scala.concurrent.duration.*
import com.github.blemale.scaffeine.*
import sbt.internal.inc.{CompileOutput, MappedFileConverter, ZincUtil}
import sbt.internal.inc.Locate
import sbt.internal.inc.javac.{JavaTools as ZincJavaTools, LocalJavaCompiler}
import sbt.internal.inc.consistent.ConsistentFileAnalysisStore
import xsbti.compile.{
  AnalysisContents,
  AnalysisStore,
  ClasspathOptions,
  ClasspathOptionsUtil,
  CompileAnalysis,
  CompileOptions,
  CompileOrder,
  CompileProgress,
  CompilerCache,
  DefinesClass,
  GlobalsCache,
  IncOptions,
  JavaTools,
  PerClasspathEntryLookup,
  PreviousResult,
  Setup
}
import scala.util.Using
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import sbt.internal.inc.ScalaInstance
import ba.sake.deder.core.{
  CacheStatsRegistry,
  DederGlobals,
  DederPath,
  FileDiagnostics,
  LargeStack,
  OTEL,
  RequestContext,
  ServerNotification,
  ServerNotificationsLogger,
  TaskCancelledException
}
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

object ZincCompiler {

  // Must stay false. A reproducible store writes every class's compilationTimestamp as a constant,
  // and Zinc detects a changed macro in an upstream module only by that timestamp (the API hash
  // does not cover the macro implementation). With constant timestamps, downstream modules keep
  // stale macro expansions. Nothing hashes inc_compile.zip, so its bytes need not be reproducible.
  private[zinc] val ReproducibleAnalysis = false

  // Only the Scala library itself. Zinc passes these JARs to scalac separately from the classpath, where macros can't
  // load classes from them. So the libraries of Scala Native must not be here: `alloc` is a macro in its nativelib.
  // The whole artifact name, because other libraries can start with the same word, e.g. `scala-library-extras_3`.
  private val ScalaLibraryJar = Seq(
    """scala-library(-\d.*)?""",
    """scala3-library(_sjs1|_native[\d.]+)?_3-.*""",
    """scalajs-library_2\.\d+-.*"""
  ).mkString("(", "|", ")\\.jar").r

  /** @param onReady called when the JAR is complete, so that dependent modules can use it */
  case class Early(jar: os.Path, onReady: () => Unit)

  private[zinc] def isScalaLibraryJar(fileName: String): Boolean = ScalaLibraryJar.matches(fileName)

  def apply(
      compilerBridgeJar: os.Path,
      cacheRegistry: CacheStatsRegistry,
      scalaVersion: String
  ): ZincCompiler =
    new ZincCompiler(compilerBridgeJar, cacheRegistry, scalaVersion)
}

class ZincCompiler(
    compilerBridgeJar: os.Path,
    cacheRegistry: CacheStatsRegistry,
    scalaVersion: String
) extends StrictLogging {
  import ZincCompiler.ReproducibleAnalysis

  private val incrementalCompiler = ZincUtil.defaultIncrementalCompiler

  // In-memory cache for Zinc analysis, avoids re-reading inc_compile.zip from disk
  private val analysisCache: Cache[os.Path, AnalysisContents] =
    Scaffeine()
      .recordStats()
      .expireAfterAccess(5.minute)
      .maximumSize(50)
      .build()

  cacheRegistry.register(s"zinc-analysis:$scalaVersion", analysisCache)

  // Cached compiler setup: classloaders, ScalaInstance, and Compilers
  // are expensive to create (JAR scanning, reflection) and can be reused
  // across compilations when the same compiler/library JARs are used.
  // Uses a proper cache (not a single Option) because cross-compilation
  // produces different compilerJars for the same scalaVersion (JVM vs JS vs Native).
  private case class CachedCompilerSetup(
      allJarsClassloader: URLClassLoader,
      compilers: xsbti.compile.Compilers
  )

  // Evicted class loaders must not be closed: a compile that takes longer than the expiry still uses them.
  // The garbage collector closes their JARs when nothing uses them anymore.
  private val setupCache: Cache[String, CachedCompilerSetup] =
    Scaffeine()
      .recordStats()
      .expireAfterAccess(5.minute)
      .maximumSize(20)
      .build()

  cacheRegistry.register(s"zinc-setup:$scalaVersion", setupCache)

  def close(): Unit = {
    setupCache.invalidateAll()
  }

  case class ZincCompileResult(
      errors: Int,
      warnings: Int,
      sourceCount: Int,
      diagnostics: List[FileDiagnostics],
      /** What the compilers reported in this run, including problems without a position. */
      problems: Seq[xsbti.Problem]
  )

  private def compilerSetupKey(
      compilerJars: Seq[os.Path],
      scalaLibraryJars: Seq[os.Path],
      javaHome: Option[Path]
  ): String =
    s"${compilerJars.map(_.toString).sorted.hashCode};${scalaLibraryJars.map(_.toString).sorted.hashCode};${javaHome.map(_.toString).getOrElse("")}"

  private def getOrCreateSetup(
      javaHome: Option[Path],
      scalaVersion: String,
      compilerJars: Seq[os.Path],
      scalaLibraryJars: Seq[os.Path]
  ): CachedCompilerSetup = {
    val key = compilerSetupKey(compilerJars, scalaLibraryJars, javaHome)
    setupCache.get(
      key,
      _ => {
        val span = OTEL.TRACER.spanBuilder("ZincCompiler.createSetup")
          .setAttribute("scalaVersion", scalaVersion)
          .startSpan()
        try {
          // Isolated bridge: only xsbti.* and sbt.internal.inc.* delegate to app classloader
          val appClassLoader = getClass.getClassLoader
          val sharedPrefixes = Seq("xsbti.", "sbt.internal.inc.")
          val bridgeClassLoader = new ClassLoader(ClassLoader.getPlatformClassLoader) {
            override def loadClass(name: String, resolve: Boolean): Class[?] =
              if sharedPrefixes.exists(name.startsWith) then
                val c = appClassLoader.loadClass(name)
                if resolve then resolveClass(c)
                c
              else super.loadClass(name, resolve)

            override def getResource(name: String): java.net.URL =
              val pathPrefixes = sharedPrefixes.map(_.replace('.', '/'))
              if pathPrefixes.exists(name.startsWith) then appClassLoader.getResource(name)
              else super.getResource(name)
          }

          val zincClassloader = new URLClassLoader(compilerJars.map(_.toURI.toURL).toArray, bridgeClassLoader)
          val libraryClassloader = new URLClassLoader(scalaLibraryJars.map(_.toURI.toURL).toArray, zincClassloader)
          val compilerClassloader = new URLClassLoader(compilerJars.map(_.toURI.toURL).toArray, libraryClassloader)
          val allJarsClassloader =
            new URLClassLoader((compilerJars ++ scalaLibraryJars).map(_.toURI.toURL).toArray, zincClassloader)

          val scalaInstance = new ScalaInstance(
            version = scalaVersion,
            loader = allJarsClassloader,
            loaderCompilerOnly = compilerClassloader,
            loaderLibraryOnly = libraryClassloader,
            libraryJars = scalaLibraryJars.map(_.toIO).toArray,
            compilerJars = compilerJars.map(_.toIO).toArray,
            allJars = (compilerJars ++ scalaLibraryJars).map(_.toIO).toArray,
            explicitActual = Some(scalaVersion)
          )

          val classpathOptions = ClasspathOptionsUtil.auto()
          val scalaCompiler = ZincUtil.scalaCompiler(scalaInstance, compilerBridgeJar.toIO, classpathOptions)
          val compilers = ZincUtil.compilers(createJavaTools(scalaInstance, classpathOptions, javaHome), scalaCompiler)

          CachedCompilerSetup(allJarsClassloader, compilers)
        } finally span.end()
      }
    )
  }

  // Like Zinc's directOrFork, but javac can be cancelled, and doesn't see the server's classes.
  // With a javaHome javac is a separate process, which doesn't have the server's classes on its classpath.
  private def createJavaTools(
      scalaInstance: ScalaInstance,
      classpathOptions: ClasspathOptions,
      javaHome: Option[Path]
  ): JavaTools = {
    val inProcessJavac = Option.when(javaHome.isEmpty)(ToolProvider.getSystemJavaCompiler).filter(_ != null)
    val javac = inProcessJavac match {
      case Some(javac) => LocalJavaCompiler(CancellableJavac(ProcessorIsolatingJavaCompiler(javac), throwIfCancelled))
      case None        => CancellableForkedJavac(javaHome, requestCancelled)
    }
    val javadoc = ZincJavaTools.directOrFork(scalaInstance, classpathOptions, javaHome).javadoc
    ZincJavaTools(javac, javadoc)
  }

  /** @param ownOutputDirs
    *   directories that only this compilation writes to. They are emptied when Zinc's analysis is lost, unreadable or
    *   from before a killed compile: Zinc would never delete the files in them that it doesn't know about.
    */
  def compile(
      javaHome: Option[Path],
      scalaVersion: String,
      compilerJars: Seq[os.Path], // compiler + reflect
      compileClasspath: Seq[os.Path],
      zincCacheFile: os.Path,
      sources: Seq[os.Path],
      classesDir: os.Path,
      scalacOptions: Seq[String],
      javacOptions: Seq[String],
      compileOrder: CompileOrder = CompileOrder.JavaThenScala,
      zincLogger: xsbti.Logger,
      moduleId: String,
      notifications: ServerNotificationsLogger,
      ownOutputDirs: Seq[os.Path] = Seq.empty,
      early: Option[ZincCompiler.Early] = None
  ): ZincCompileResult = {
    val scalaLibraryJars = compileClasspath.filter(p => ZincCompiler.isScalaLibraryJar(p.last))

    val setup = getOrCreateSetup(javaHome, scalaVersion, compilerJars, scalaLibraryJars)

    val oldClassloader = Thread.currentThread().getContextClassLoader
    Thread.currentThread().setContextClassLoader(setup.allJarsClassloader)
    try {
      doCompile(
        compileClasspath = compileClasspath,
        compilers = setup.compilers,
        zincCacheFile = zincCacheFile,
        sources = sources,
        classesDir = classesDir,
        scalacOptions = scalacOptions,
        javacOptions = javacOptions,
        compileOrder = compileOrder,
        zincLogger = zincLogger,
        moduleId = moduleId,
        notifications = notifications,
        ownOutputDirs = ownOutputDirs,
        early = early
      )
    } finally {
      Thread.currentThread().setContextClassLoader(oldClassloader)
    }
  }

  private def doCompile(
      compileClasspath: Seq[os.Path],
      compilers: xsbti.compile.Compilers,
      zincCacheFile: os.Path,
      sources: Seq[os.Path],
      classesDir: os.Path,
      scalacOptions: Seq[String],
      javacOptions: Seq[String],
      compileOrder: CompileOrder,
      zincLogger: xsbti.Logger,
      moduleId: String,
      notifications: ServerNotificationsLogger,
      ownOutputDirs: Seq[os.Path],
      early: Option[ZincCompiler.Early]
  ): ZincCompileResult = {
    // Root-relative file ids + machine-independent analysis keep .deder/out relocatable
    // (copying the project to another directory must not force a full recompile).
    // allowMachinePath: paths outside the project (coursier jars, JDK) stay absolute.
    val projectRoot = DederGlobals.projectRootDir.toNIO
    val converter = MappedFileConverter(Map("PROJECT_ROOT" -> projectRoot), true)
    val relocatableAnalysis = new RelocatableAnalysis(converter)
    val mappers = RelocatableMappers(projectRoot)
    val sourcesVFs = sources.map(s => converter.toVirtualFile(s.toNIO)).toArray
    val classpathVFs = compileClasspath.map(f => converter.toVirtualFile(f.toNIO)).toArray

    // Build classpath analysis map for inter-module incremental compilation.
    // When compiling module B that depends on A, Zinc needs A's CompileAnalysis
    // to track cross-module dependencies and avoid unnecessary recompilation.
    // A's classesDir is on B's compileClasspath; A's zinc cache is at
    // classesDir.parent/zinc/inc_compile.zip (Deder's compile output layout:
    // .deder/out/<module>/compile/{classes,zinc,semanticdb,generatedSources}).
    val classpathAnalysisMap: Map[Path, CompileAnalysis] =
      compileClasspath.flatMap { entryPath =>
        val entryNio = entryPath.toNIO
        // entryNio is <module>/compile/classes, parent is <module>/compile
        val inferredZincCacheNio =
          entryNio.getParent.resolve("zinc").resolve("inc_compile.zip")
        val inferredZincCache = os.Path(inferredZincCacheNio)
        val contentsOpt =
          if os.exists(inferredZincCache) then
            val store = ConsistentFileAnalysisStore.binary(
              file = inferredZincCache.toIO,
              mappers = mappers,
              reproducible = ReproducibleAnalysis,
              parallelism = math.min(Runtime.getRuntime.availableProcessors(), 8)
            )
            readAnalysis(store, inferredZincCache)
          else None
        contentsOpt.map(ac => entryNio -> relocatableAnalysis.read(ac.getAnalysis))
      }.toMap

    val compileOptions = CompileOptions.of(
      /*_classpath =*/ classpathVFs,
      /*_sources =*/ sourcesVFs,
      /*_classesDirectory =*/ classesDir.toNIO,
      /*_scalacOptions =*/ (scalacOptions ++ early.toSeq.flatMap(e => Seq("-Ypickle-write", e.jar.toString))).toArray,
      /*_javacOptions =*/ javacOptions.toArray,
      /*_maxErrors =*/ 100,
      /*_sourcePositionMapper =*/ null,
      /*_order =*/ compileOrder,
      /*_temporaryClassesDirectory =*/ Optional.empty[Path](),
      /*_converter =*/ Optional.of[xsbti.FileConverter](converter),
      /*_stamper =*/ Optional.empty[xsbti.compile.analysis.ReadStamps](),
      /*_earlyOutput =*/ early.map(e => CompileOutput(e.jar.toNIO): xsbti.compile.Output).toJava
    )

    val analysisStore = ConsistentFileAnalysisStore.binary(
      file = zincCacheFile.toIO,
      mappers = mappers,
      reproducible = ReproducibleAnalysis,
      // No need to utilize more than 8 cores to serialize a small file
      parallelism = math.min(Runtime.getRuntime.availableProcessors(), 8)
    )
    // exists while a compile runs, so it's still there after the server was killed
    val runningMarker = zincCacheFile / os.up / s"${zincCacheFile.last}.running"
    if os.exists(runningMarker) then os.remove(zincCacheFile)
    val previousResult = locally {
      val span = OTEL.TRACER.spanBuilder("ZincCompiler.analysisStore.get")
        .setAttribute("moduleId", moduleId)
        .startSpan()
      try {
        val previous = readAnalysis(analysisStore, zincCacheFile).toJava
        PreviousResult.of(
          previous.map(ac => relocatableAnalysis.read(ac.getAnalysis)),
          previous.map(_.getMiniSetup)
        )
      } finally span.end()
    }
    if ownOutputDirs.nonEmpty then {
      if previousResult.analysis.isEmpty then
        ownOutputDirs.filter(os.exists).flatMap(os.list(_)).foreach(os.remove.all(_))
      os.write.over(runningMarker, "", createFolders = true)
    }

    val reporter = new DederZincReporter(moduleId, notifications, zincLogger, relocatableAnalysis.withRealSourceFile)
    // next to the early JAR like the full analysis is next to the classes, so classpathAnalysisMap finds it
    val earlyAnalysisStore = early.map { e =>
      os.makeDir.all(e.jar / os.up / "zinc")
      EarlyOutputStore(
        e.jar,
        ConsistentFileAnalysisStore.binary(
          file = (e.jar / os.up / "zinc" / "inc_compile.zip").toIO,
          mappers = mappers,
          reproducible = ReproducibleAnalysis,
          parallelism = math.min(Runtime.getRuntime.availableProcessors(), 8)
        )
      )
    }
    val setup = getSetup(
      zincCacheFile.toNIO, reporter, moduleId, notifications, converter, classpathAnalysisMap, early, earlyAnalysisStore
    )
    val inputs = xsbti.compile.Inputs.of(compilers, compileOptions, setup, previousResult)

    logger.debug(
      s"""Starting compilation
         |  module: $moduleId
         |  compileClasspath: ${compileClasspath.mkString(", ")}
         |  sources: ${sources.size}
         |  classesDir: $classesDir
         |  scalacOptions: ${scalacOptions.mkString(" ")}
         |  javacOptions: ${javacOptions.mkString(" ")}
         |""".stripMargin
    )

    // Holds the fresh analysis on success; stays None if compile throws (errors) before
    // producing one, in which case we fall back to the reporter's problems below.
    var lastAnalysis: Option[CompileAnalysis] = None
    var analysisStored = false
    val startedAtMillis = System.currentTimeMillis()
    try {
      notifications.add(ServerNotification.CompileStarted(moduleId, sources))
      val compileSpan = OTEL.TRACER.spanBuilder("ZincCompiler.incrementalCompile")
        .setAttribute("moduleId", moduleId)
        .setAttribute("sources.count", sources.size.toLong)
        .startSpan()
      val newResult =
        try LargeStack.run(s"deder-compile-$moduleId")(incrementalCompiler.compile(inputs, zincLogger))
        finally compileSpan.end()
      if requestCancelled() then {
        // The Scala 3 compiler bridge does not throw when CompileProgress.advance cancels it: it stops
        // early and Zinc returns an analysis that lists the sources as compiled but has none of the
        // classes the skipped phases would have written. Storing it would make the next compile a
        // no-op with missing classes, so keep the previous analysis.
        throw TaskCancelledException(s"Compilation of $moduleId was cancelled")
      }
      lastAnalysis = Some(newResult.analysis())
      val storeSpan = OTEL.TRACER.spanBuilder("ZincCompiler.analysisStore.set")
        .setAttribute("moduleId", moduleId)
        .startSpan()
      try {
        val contents = AnalysisContents.create(relocatableAnalysis.write(newResult.analysis()), newResult.setup())
        analysisStore.set(contents)
        analysisStored = true
      } finally storeSpan.end()
    } catch {
      case e: (TaskCancelledException | InterruptedException) => throw e
      // The Scala 2 compiler bridge throws when it is cancelled
      case NonFatal(_) if requestCancelled() => throw TaskCancelledException(s"Compilation of $moduleId was cancelled")
      // LinkageError and StackOverflowError are not NonFatal, but compiler plugins and macros do cause them
      case e @ (NonFatal(_) | _: LinkageError | _: StackOverflowError) =>
        // Reported errors make the result unsuccessful. Without them (e.g. a crash after some warnings, or javac
        // failing after scalac succeeded) returning a result would count as a successful compile.
        if !reporter.hasErrors() then {
          notifications.add(
            ServerNotification.logError(
              "Compilation failed, but the compiler reported no errors.",
              Some(moduleId),
              source = Some("zinc")
            )
          )
          val warningsCount = reporter.problems().count(_.severity == xsbti.Severity.Warn)
          notifications.add(ServerNotification.CompileFailed(moduleId, 0, warningsCount))
          e match {
            case NonFatal(_) => throw e
            case _ =>
              val hint = JavacOptions.missingModuleHint(e).map(h => s". $h").getOrElse("")
              throw RuntimeException(s"Compiler crashed: $e$hint", e)
          }
        }
    } finally {
      if !analysisStored then deleteFilesWrittenSince(classesDir, startedAtMillis)
      os.remove(runningMarker)
    }

    val problems = reporter.problems()
    val errorsCount = problems.count(_.severity == xsbti.Severity.Error)
    val warningsCount = problems.count(_.severity == xsbti.Severity.Warn)
    notifications.add(
      if errorsCount > 0 then ServerNotification.CompileFailed(moduleId, errorsCount, warningsCount)
      else ServerNotification.CompileFinished(moduleId, errorsCount, warningsCount)
    )

    val diagnosticsMap: Map[DederPath, List[ba.sake.deder.core.CompileDiagnostic]] =
      lastAnalysis match {
        case Some(analysis: sbt.internal.inc.Analysis) =>
          // SourceInfos is the complete, Zinc-maintained per-file picture: reported problems for
          // ALL sources in the analysis, not only files recompiled this run. This is what keeps
          // warnings on untouched files from being dropped on an incremental compile.
          val allProblems =
            analysis.readSourceInfos.getAllSourceInfos.values().asScala
              .flatMap(_.getReportedProblems.toSeq)
              .toSeq
          DiagnosticConversion.groupByFile(allProblems, sources, DederGlobals.projectRootDir)
        case _ =>
          // Failure path (compile threw before producing analysis): use this run's reported
          // problems. Untouched-file warnings are not restored while the build is broken.
          DiagnosticConversion.groupByFile(problems.toSeq, sources, DederGlobals.projectRootDir)
      }
    val diagnostics = diagnosticsMap.map((file, diags) => FileDiagnostics(file, diags)).toList

    ZincCompileResult(errorsCount, warningsCount, sources.size, diagnostics, problems.toSeq)
  }

  /** Zinc doesn't close a file that isn't gzipped, e.g. an empty one. On Windows it then can't replace the file. */
  private def readAnalysis(store: AnalysisStore, file: os.Path): Option[AnalysisContents] = {
    val isGzipped = os.exists(file) && Using(os.read.inputStream(file))(GZIPInputStream(_)).isSuccess
    if isGzipped then store.get().toScala else None
  }

  /** Deletes what a cancelled or failed run wrote, because no stored analysis describes those files. Zinc records only
    * new class files as javac's outputs, so the next run would not record a leftover one: it would then stay after its
    * source is deleted, or keep the code of an undone edit.
    */
  private def deleteFilesWrittenSince(dir: os.Path, millis: Long): Unit = {
    // some file systems store modification times in whole seconds; deleting too much only costs a recompile
    val since = millis / 1000 * 1000
    if os.exists(dir) then
      os.walk.stream.attrs(dir)
        .collect { case (file, attrs) if attrs.isFile && attrs.mtime.toMillis >= since => file }
        .toSeq
        .foreach(os.remove(_))
  }

  // Only the in-process javac calls this. The setup is shared by all modules, so there is no module to mention.
  private def throwIfCancelled(): Unit =
    if requestCancelled() then throw TaskCancelledException("Compilation was cancelled")

  private def requestCancelled(): Boolean = {
    val requestId = RequestContext.current.get().requestId
    requestId != null && Option(DederGlobals.cancellationTokens.get(requestId)).exists(_.get())
  }

  private def getSetup(
      cacheFile: Path,
      reporter: xsbti.Reporter,
      moduleId: String,
      notifications: ServerNotificationsLogger,
      converter: MappedFileConverter,
      classpathAnalysis: Map[Path, CompileAnalysis],
      early: Option[ZincCompiler.Early],
      earlyAnalysisStore: Option[EarlyOutputStore]
  ): Setup = {
    val perClasspathEntryLookup: PerClasspathEntryLookup = new PerClasspathEntryLookup {
      override def analysis(classpathEntry: xsbti.VirtualFile): Optional[CompileAnalysis] =
        classpathAnalysis.get(converter.toPath(classpathEntry))
          .map(Optional.of(_))
          .getOrElse(Optional.empty[CompileAnalysis])

      override def definesClass(classpathEntry: xsbti.VirtualFile): DefinesClass = (className: String) =>
        Locate.definesClass(classpathEntry).apply(className)
    }

    val skip: Boolean = false
    val cache: GlobalsCache = CompilerCache.getDefault
    // Scala 3 reads APIs from .tasty files, so deleting only .class products can leave
    // downstream compilation succeeding against a source that no longer exists.
    // This applies to Scala 2 too: after switching a module from Scala 3, its old .tasty files must go.
    // Scala Native's .nir files (incl. per-lambda ones) must be deleted too, see [[NirFiles]].
    // Likewise Scala.js's .sjsir files: a stale one keeps a renamed test suite reachable
    // (reflective instantiation) and breaks linking once something it calls changes.
    // All are no-ops on modules that don't produce such files.
    val tastyFiles = xsbti.compile.TastyFiles.instance()
    val scalaJsFiles = xsbti.compile.ScalaJSFiles.instance()
    val auxiliaryClassFiles: Array[xsbti.compile.AuxiliaryClassFiles] =
      Array(tastyFiles, NirFiles, scalaJsFiles)
    val incOptions: IncOptions = IncOptions.of().withAuxiliaryClassFiles(auxiliaryClassFiles)

    val startedNanos = System.nanoTime()
    val compileProgress = new CompileProgress {
      override def afterEarlyOutput(success: Boolean): Unit = {
        logger.debug(s"Early output of $moduleId: $success, after ${(System.nanoTime() - startedNanos) / 1000000} ms")
        // no success: the module has macros, which need class files
        // Runs on a thread of the compiler, without fork-locals. The executor checks if the request was cancelled.
        if success then {
          earlyAnalysisStore.foreach(_.deleteStaleTasty())
          early.foreach(_.onReady())
        }
      }

      override def advance(current: Int, total: Int, prevPhase: String, nextPhase: String): Boolean = {
        notifications.add(
          ServerNotification.TaskProgress(moduleId, "compile", current.toLong, total.toLong)
        )
        !requestCancelled()
      }
    }

    Setup.of(
      perClasspathEntryLookup,
      skip,
      cacheFile,
      cache,
      incOptions,
      reporter,
      Optional.of[CompileProgress](compileProgress),
      earlyAnalysisStore.map(store => store: xsbti.compile.AnalysisStore).toJava,
      Array.empty[xsbti.T2[String, String]] // extra
    )
  }
}
