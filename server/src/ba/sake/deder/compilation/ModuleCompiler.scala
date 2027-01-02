package ba.sake.deder.compilation

import java.io.File
import java.util.function.Supplier
import xsbti.compile.CompileOrder
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.{CompileOrder as ConfigCompileOrder, JavaTestModule, ScalaJsModule, ScalaModule, ScalaTestModule}
import ba.sake.deder.deps.{Dependency, DependencyJars}
import ba.sake.deder.plugin.Hashable
import ba.sake.deder.zinc.{DederZincLogger, JavacOptions, JdkUtils, ZincCompiler, ZincCompilersCache}

object ModuleCompiler {

  /** Results of the tasks that `compile` depends on. */
  case class Inputs(
      sourceFiles: Seq[DederPath],
      allGeneratedSourceFiles: Seq[DederPath],
      javaHome: Option[os.Path],
      javaVersion: Option[String],
      javacOptions: Seq[String],
      scalacOptions: Seq[String],
      scalaVersion: String,
      compilerJars: DependencyJars,
      dependencyJars: DependencyJars,
      compileOnlyJars: DependencyJars,
      scalacPlugins: DependencyJars,
      javacAnnotationProcessors: DependencyJars,
      javaSemanticdbVersion: String,
      scalaSemanticdbVersion: String,
      semanticdbEnabled: Boolean,
      compileOrderName: String,
      multiReleaseVersions: Seq[MultiReleaseVersion]
  )
}

/** Compiles a module with Zinc, the implementation of the `compile` task. */
class ModuleCompiler(zincCompilersCache: ZincCompilersCache) {

  def compile(ctx: TaskExecContext[CompileResult, ?], inputs: ModuleCompiler.Inputs): CompileResult = {
    import inputs.*
    // classes and semanticdb dirs are this task's OWN outputs — derive their paths instead of
    // taking content-hashed dependencies on them (which would make the cache key self-referential).
    val classesDir = ctx.out / "classes"
    val semanticdbDir = DederPath(ctx.out / "semanticdb")
    val generatedSourcesDir = DederPath(ctx.out / "generatedSources")

    // Upstream module class dirs come from transitive compile outputs (this is a transitive
    // task). Their change-detection is via the transitive results' outputHashes, not by us
    // content-hashing the dirs. Own classes dir is added below for javac annotation processing.
    // A module that is still compiling only has its early output.
    val upstreamClassesDirs =
      ctx.transitiveResults.flatten.map(r => r.early.map(_.jar).getOrElse(r.classesDir).absPath)
    val depsJars = dependencyJars.files
    // Own classes dir on the classpath so javac-annotation-processor-generated sources are
    // visible to scalac within this same compile (the original reason for feeding own classes).
    // Classpath.++ dedups keeping the last occurrence (shadowing order); upstream dirs from
    // transitiveResults may repeat across depth levels — keep-last resolves them correctly.
    val fullCompileClasspath =
      (Classpath(Seq(classesDir)) ++ Classpath(upstreamClassesDirs) ++ Classpath(depsJars) ++ Classpath(
        compileOnlyJars.files
      )).entries

    JdkUtils.checkCompat(JdkUtils.getVersion(scala.util.Properties.javaSpecVersion), scalaVersion)

    val zincCacheFile = ctx.out / "zinc" / "inc_compile.zip"

    val allSources = (sourceFiles ++ allGeneratedSourceFiles).distinct.map(_.absPath)
    if allSources.exists(_.ext == "java") then
      for
        version <- javaVersion
        jdk <- javaHome.fold(Option(Runtime.version().feature()))(JvmUtils.javaVersion)
      do JdkUtils.checkJavaVersion(version, jdk)
    val (moduleInfos, plainSources) = allSources.partition(JavaModules.isModuleInfo)
    // tests run on the classpath, in the same packages as the main code, which two modules can't share
    val isTest = ctx.module match {
      case _: (JavaTestModule | ScalaTestModule) => true
      case _                                     => false
    }
    if isTest then
      moduleInfos.foreach { file =>
        val path = file.relativeTo(DederGlobals.projectRootDir)
        ctx.notifications.add(
          ServerNotification.logInfo(s"Ignoring $path, tests run on the classpath", Some(ctx.module.id))
        )
      }
    // for an older Java version `module-info.java` is compiled separately, like libraries for Java 8 do it
    val (sources, separateModuleInfos) =
      if isTest then (plainSources, Seq.empty)
      else if JavaModules.isSupportedBy(javaVersion, javacOptions) then (allSources, Seq.empty)
      else (plainSources, moduleInfos)
    val modulePathOptions =
      if isTest || moduleInfos.isEmpty then Seq.empty
      else JavaModules.modulePathOptions(fullCompileClasspath.filterNot(_ == classesDir), javacOptions, moduleInfos)

    // Zinc tracks the classpath JARs, but of compiler plugins and annotation processors only their paths in the
    // options. A changed SNAPSHOT or republished `.m2` JAR keeps its path, so drop Zinc's analysis and this task's
    // outputs to recompile everything.
    // The same for `module-info`, of this module and of those it depends on: Zinc doesn't know that it decides which
    // classes the other sources can see.
    val compilerPluginsHash = {
      val pluginsHash = Hashable[(DependencyJars, DependencyJars)].hash((scalacPlugins, javacAnnotationProcessors))
      if isTest || moduleInfos.isEmpty then pluginsHash
      else
        val upstreamModuleInfos = upstreamClassesDirs.map(_ / "module-info.class").filter(os.exists)
        Hashable[(String, Seq[os.Path])].hash((pluginsHash, (moduleInfos ++ upstreamModuleInfos).distinct))
    }
    val compilerPluginsHashFile = ctx.out / "zinc" / "compiler-plugins.hash"
    if os.exists(compilerPluginsHashFile) && os.read(compilerPluginsHashFile) != compilerPluginsHash then {
      ctx.notifications.add(
        ServerNotification.logInfo(
          "Compiler plugins, annotation processors or `module-info.java` changed, recompiling all sources",
          Some(ctx.module.id)
        )
      )
      os.remove.all(zincCacheFile)
      os.remove.all(classesDir)
      os.remove.all(generatedSourcesDir.absPath)
      os.remove.all(ctx.out / "early")
    }
    os.write.over(compilerPluginsHashFile, compilerPluginsHash, createFolders = true)

    // annotation processors need generated sources dir to exist
    os.makeDir.all(generatedSourcesDir.absPath)

    val zincLogger = new DederZincLogger(ctx.notifications, ctx.module.id)

    // semanticdb javac annotation processor (when enabled)
    val semanticdbJavacJar =
      if semanticdbEnabled then
        ctx.dependencyResolver.fetchFiles(
          Seq(Dependency.make(s"com.sourcegraph:semanticdb-javac:${javaSemanticdbVersion}", scalaVersion))
        )
      else Seq.empty
    val allJavacAnnotationProcessors = javacAnnotationProcessors.files ++ semanticdbJavacJar

    def makeJavacOptions(
        options: Seq[String],
        release: Option[String],
        processors: Seq[os.Path],
        generatedDir: os.Path
    ): Seq[String] =
      JavacOptions.withDebugInfo(options) ++
        Option
          .when(processors.nonEmpty)(
            Seq("-s", generatedDir.toString, "-processorpath", processors.mkString(File.pathSeparator))
          )
          .toSeq
          .flatten ++
        release.map(JavacOptions.forJavaVersion(_, options, JvmUtils.isJava8(javaHome))).getOrElse(Seq.empty)

    val finalJavacOptions =
      Option.when(separateModuleInfos.isEmpty)(modulePathOptions).toSeq.flatten ++
      makeJavacOptions(javacOptions, javaVersion, allJavacAnnotationProcessors, generatedSourcesDir.absPath) ++
      // https://github.com/sourcegraph/scip-java/issues/390
      Option.when(semanticdbEnabled)(
        s"-Xplugin:semanticdb -sourceroot:${DederGlobals.projectRootDir} -targetroot:${semanticdbDir.absPath} -build-tool:sbt"
      )

    // For Scala 2: add semanticdb-scalac plugin (when enabled)
    val semanticdbScalacJar =
      if semanticdbEnabled && !scalaVersion.startsWith("3.") then
        ctx.dependencyResolver.fetchFiles(
          Seq(Dependency.make(s"org.scalameta:::semanticdb-scalac:${scalaSemanticdbVersion}", scalaVersion))
        )
      else Seq.empty
    val allScalacPlugins = scalacPlugins.files ++ semanticdbScalacJar

    val semanticDbScalacOpts =
      if !semanticdbEnabled then Seq.empty
      else if scalaVersion.startsWith("3.") then
        Seq(
          "-Xsemanticdb",
          "-sourceroot",
          DederGlobals.projectRootDir.toString,
          "-semanticdb-target",
          semanticdbDir.absPath.toString
        )
      else
        Seq(
          "-Yrangepos",
          s"-P:semanticdb:sourceroot:${DederGlobals.projectRootDir}",
          s"-P:semanticdb:targetroot:${semanticdbDir.absPath}"
        )
    val platformSpecificScalacOptions = ctx.module match {
      case module: ScalaJsModule => if scalaVersion.startsWith("3.") then Seq("-scalajs") else Seq.empty
      case _                     => Seq.empty
    }
    val finalScalacOptions =
      scalacOptions ++ allScalacPlugins
        .map(p => s"-Xplugin:${p.toString}") ++ platformSpecificScalacOptions ++ semanticDbScalacOpts

    val compileOrder = ConfigCompileOrder.valueOf(compileOrderName) match {
      case ConfigCompileOrder.JAVA_THEN_SCALA => CompileOrder.JavaThenScala
      case ConfigCompileOrder.SCALA_THEN_JAVA => CompileOrder.ScalaThenJava
      case ConfigCompileOrder.MIXED           => CompileOrder.Mixed
    }

    val multiReleaseSourceFiles = multiReleaseVersions.map { v =>
      v -> v.sourceFiles(ctx.module).filterNot(isTest && JavaModules.isModuleInfo(_))
    }
    // Always compiled from scratch: there are only a few of these sources, and they replace classes that they are
    // compiled against, which Zinc's analysis doesn't expect. Also deletes versions removed from the config.
    val multiReleaseDir = DederGlobals.multiReleaseDir(ctx.module.id)
    val multiReleaseClassesDir = DederGlobals.multiReleaseClassesDir(ctx.module.id)
    os.remove.all(multiReleaseDir)
    val moduleInfoDir = ctx.out / "moduleInfo"
    if os.exists(moduleInfoDir) then {
      // Zinc's analysis of the other sources doesn't know about it
      os.remove(classesDir / "module-info.class")
      os.remove.all(moduleInfoDir)
    }

    val allSourceFiles = (sourceFiles ++ allGeneratedSourceFiles).distinct
    // Not in the cache key: it doesn't change the class files. Zinc recompiles everything when it's turned on, because
    // the option for the early JAR is new, so the JAR always has all classes.
    val isPipelined = ctx.module match {
      case m: ScalaModule =>
        m.zincOptions.pipelining && multiReleaseVersions.isEmpty && Pipelining.isSupported(scalaVersion, allSourceFiles)
      case _ => false
    }
    val early = Option.when(isPipelined) {
      val jar = ctx.out / "early" / "early.jar"
      os.makeDir.all(jar / os.up)
      // created here, because the compiler calls `onReady` on its own thread, which has no project context
      val result = CompileResult(
        classesDir = DederPath(classesDir),
        errors = 0,
        warnings = 0,
        sourceCount = allSourceFiles.size,
        inputsHash = ctx.inputsHash,
        pipelined = true,
        early = Some(EarlyOutput(DederPath(jar), scalaVersion))
      )
      ZincCompiler.Early(jar, onReady = () => ctx.earlyResult(result))
    }

    val sem = DederGlobals.compileSemaphore
    sem.acquire()
    val zincResults =
      try {
        val zincCompiler = zincCompilersCache.get(scalaVersion, ctx.dependencyResolver)
        def compile(notifications: ServerNotificationsLogger) =
          zincCompiler.compile(
            javaHome = javaHome.map(_.toNIO),
            scalaVersion = scalaVersion,
            compilerJars = compilerJars.files,
            compileClasspath = fullCompileClasspath,
            zincCacheFile = zincCacheFile,
            sources = sources,
            classesDir = classesDir,
            scalacOptions = finalScalacOptions,
            javacOptions = finalJavacOptions,
            compileOrder = compileOrder,
            zincLogger = zincLogger,
            moduleId = ctx.module.id,
            notifications = notifications,
            ownOutputDirs = Seq(classesDir, generatedSourcesDir.absPath, semanticdbDir.absPath, ctx.out / "early"),
            early = early
          )
        // Zinc loads the classes to read their API, which fails when they are for a newer Java than the server's.
        // It only needs the API for incremental compilation.
        val versionZincLogger = new DederZincLogger(ctx.notifications, ctx.module.id) {
          override def warn(msg: Supplier[String]): Unit =
            if !msg.get().startsWith("Error reading API from class file") then super.warn(msg)
        }
        def compileModuleInfos(notifications: ServerNotificationsLogger) = {
          os.makeDir.all(moduleInfoDir)
          zincCompiler.compile(
            javaHome = javaHome.map(_.toNIO),
            scalaVersion = scalaVersion,
            compilerJars = compilerJars.files,
            compileClasspath = fullCompileClasspath,
            zincCacheFile = moduleInfoDir / "inc_compile.zip",
            sources = separateModuleInfos,
            classesDir = classesDir, // javac checks that the exported packages have classes
            scalacOptions = Seq.empty,
            javacOptions = modulePathOptions ++ Seq("--release", JavaModules.MinJavaVersion.toString),
            compileOrder = compileOrder,
            zincLogger = versionZincLogger,
            moduleId = ctx.module.id,
            notifications = notifications
          )
        }
        // `olderVersions`: classes of older versions, newest first, like the JVM looks them up
        def compileVersion(
            version: MultiReleaseVersion,
            sources: Seq[os.Path],
            olderVersions: Seq[os.Path],
            notifications: ServerNotificationsLogger
        ) = {
          val versionClassesDir = multiReleaseClassesDir / MultiRelease.versionDir(version.version)
          val versionGeneratedDir = multiReleaseDir / "generatedSources" / version.version.toString
          os.makeDir.all(versionClassesDir)
          os.makeDir.all(versionGeneratedDir)
          val versionModuleOptions = JavaModules.versionOptions(
            fullCompileClasspath.filterNot(_ == classesDir),
            javacOptions ++ version.javacOptions,
            sources.filter(JavaModules.isModuleInfo),
            olderVersions ++ Seq(classesDir)
          )
          zincCompiler.compile(
            javaHome = javaHome.map(_.toNIO),
            scalaVersion = scalaVersion,
            compilerJars = compilerJars.files,
            compileClasspath = (versionClassesDir +: olderVersions) ++ fullCompileClasspath,
            zincCacheFile = multiReleaseDir / "zinc" / s"${version.version}.zip",
            sources = sources,
            classesDir = versionClassesDir,
            scalacOptions = Seq.empty,
            javacOptions = versionModuleOptions ++ makeJavacOptions(
              javacOptions ++ version.javacOptions,
              Some(version.version.toString),
              javacAnnotationProcessors.files,
              versionGeneratedDir
            ),
            compileOrder = compileOrder,
            zincLogger = versionZincLogger,
            moduleId = ctx.module.id,
            notifications = notifications
          )
        }

        if multiReleaseVersions.isEmpty && separateModuleInfos.isEmpty then Seq(compile(ctx.notifications))
        else {
          val notifications = SingleCompilationNotifications(ctx.notifications, ctx.module.id)
          try {
            val baseResult = compile(notifications)
            val baseResults =
              if separateModuleInfos.isEmpty || baseResult.errors > 0 then Seq(baseResult)
              else Seq(baseResult, compileModuleInfos(notifications))
            multiReleaseSourceFiles.foldLeft((baseResults, Seq.empty[os.Path])) {
              case ((results, olderVersions), (version, sources)) =>
                if results.last.errors > 0 then (results, olderVersions)
                else
                  (
                    results ++ Seq(compileVersion(version, sources, olderVersions, notifications)),
                    (multiReleaseClassesDir / MultiRelease.versionDir(version.version)) +: olderVersions
                  )
            }._1
          } finally notifications.finish()
        }
      } finally {
        sem.release()
      }

    CompileResult(
      classesDir = DederPath(classesDir),
      errors = zincResults.map(_.errors).sum,
      warnings = zincResults.map(_.warnings).sum,
      sourceCount = zincResults.map(_.sourceCount).sum,
      diagnostics = zincResults.flatMap(_.diagnostics).toList,
      // Output token: carry our own inputsHash so downstream/jar/publish key on input identity
      // instead of re-hashing the (huge) classes dir. See Hashable[CompileResult].
      inputsHash = ctx.inputsHash,
      pipelined = isPipelined
    )
  }
}
