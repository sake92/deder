package ba.sake.deder.importing.sbt

import ba.sake.deder.importing.common.DederPklRenderer
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

class SbtImporter(
    serverNotificationsLogger: ServerNotificationsLogger,
    private[sbt] val runSbtExportCommand: Seq[String] => Int
) {

  def this(serverNotificationsLogger: ServerNotificationsLogger) =
    this(serverNotificationsLogger, SbtImporter.runSbtExportCommand(serverNotificationsLogger))

  private val sbtExportBuildVersion = "0.2.0+2-6bf9b644-SNAPSHOT"

  def doImport(): String = {
    dumpSbtBuild()
    val exportedSbtModules = readAndParseExportedModules()
    val analyzer = new SbtProjectAnalyzer(serverNotificationsLogger)
    val build = analyzer.analyze(exportedSbtModules)
    val pklContent = DederPklRenderer.render(build)
    val summary = analyzer.summary()
    summary.log(serverNotificationsLogger)
    val copies = analyzer.generatedFileCopies()
    copies.foreach((to, from) => os.copy.over(from, to, createFolders = true))
    val configurations = SbtImporter.unmappedConfigurations(os.pwd, exportedSbtModules.map(_.payload))
    val warnings = SbtImporter.unmappedSettingsWarning(os.pwd, configurations) ++
      configurations.map(SbtImporter.unmappedConfigurationWarning(os.pwd, _)) ++
      SbtImporter.sourceFiltersWarning(os.pwd) ++
      SbtImporter.generatedFilesWarning(copies.size)
    warnings.foreach { warning =>
      serverNotificationsLogger.add(ServerNotification.logWarning(warning))
    }
    pklContent
  }

  private def dumpSbtBuild() = {
    val exportDir = os.pwd / "target/build-export"
    if os.exists(exportDir) then os.remove.all(exportDir)
    os.makeDir.all(exportDir)

    val sbtCmd = SbtImporter.sbtExportCommand(os.pwd)
    val snapshotsRepository =
      if sbtExportBuildVersion.endsWith("-SNAPSHOT") then
        """resolvers += "Central snapshots" at "https://central.sonatype.com/repository/maven-snapshots/"
          |""".stripMargin
      else ""
    val exportBuildStructurePluginSource =
      snapshotsRepository + s"""addSbtPlugin("ba.sake" % "sbt-build-extract" % "$sbtExportBuildVersion")
         |libraryDependencies += "ba.sake" %% "sbt-build-extract-core" % "$sbtExportBuildVersion"
         |ThisBuild / libraryDependencySchemes ++= Seq("upickle", "upickle-core", "upickle-implicits", "ujson", "upack", "geny")
         |  .map(name => "com.lihaoyi" %% name % VersionScheme.Always)
         |""".stripMargin
    val exportBuildStructurePluginPath = os.pwd / "project/exportBuildStructure.sbt"
    os.makeDir.all(exportBuildStructurePluginPath / os.up)
    os.write.over(exportBuildStructurePluginPath, exportBuildStructurePluginSource)
    try {
      val exitCode = runSbtExportCommand(sbtCmd)
      if exitCode != 0 then
        throw new IllegalStateException(s"'${sbtCmd.mkString(" ")}' failed with exit code $exitCode.")
    } finally {
      if os.exists(exportBuildStructurePluginPath) then os.remove(exportBuildStructurePluginPath)
    }
  }

  private def readAndParseExportedModules(): IndexedSeq[ExportedProjectExportFile] = {
    val exportDir = os.pwd / "target/build-export"
    val exportedSbtModuleFiles = os.list(exportDir).filter(_.ext == "json")
    exportedSbtModuleFiles.map(mf => ExportedProjectExportFile.parse(mf, os.read(mf)))
  }

}

object SbtImporter {

  // used for builds that don't set their sbt version: the installed sbt may default to sbt 2
  private val DefaultSbtVersion = "1.13.2"

  private def configuredSbtVersion(projectRoot: os.Path): Option[String] = {
    val buildProperties = projectRoot / "project/build.properties"
    if os.exists(buildProperties) then
      """(?m)^\s*sbt\.version\s*[=:]\s*(\S+)""".r.findFirstMatchIn(os.read(buildProperties)).map(_.group(1))
    else None
  }

  /** Sets the sbt version of builds that don't have one, as sbt itself does. It has to be in the file, not only in
    * `-Dsbt.version`: without it the launcher of sbt 2 also starts a background sbt server, which keeps running.
    */
  private[sbt] def ensureSbtVersion(projectRoot: os.Path): Unit =
    if configuredSbtVersion(projectRoot).isEmpty then {
      val buildProperties = projectRoot / "project/build.properties"
      val existing = if os.exists(buildProperties) then os.read(buildProperties) else ""
      val separator = if existing.isEmpty || existing.endsWith("\n") then "" else "\n"
      os.write.over(buildProperties, s"$existing${separator}sbt.version=$DefaultSbtVersion\n", createFolders = true)
    }

  private[sbt] def sbtExportCommand(projectRoot: os.Path): Seq[String] = {
    val executable = if scala.util.Properties.isWin then "sbt.bat" else "sbt"
    // by default sbt 2 starts a background sbt server, which keeps running
    val noBackgroundServer = Option.when(configuredSbtVersion(projectRoot).exists(_.startsWith("2.")))("--server")
    Seq(executable) ++ noBackgroundServer ++ Seq("exportAllBuildStructures")
  }

  // sbt setting -> properties in deder.pkl
  private val unmappedSettings = Seq(
    "mainClass" -> "`mainClass`",
    "javaOptions" -> "`jvmOptions`"
  )

  // of `nativeConfig`, sbt-build-extract exports only `multithreading`, `gc`, `mode` and `lto`
  private val unmappedNativeOptions = Seq(
    "withLinkingOptions" -> "nativeLinkingOptions",
    "withCompileOptions" -> "nativeCompileOptions",
    "withCOptions" -> "nativeCOptions",
    "withCppOptions" -> "nativeCppOptions",
    "withEmbedResources" -> "embedResources",
    "withResourceIncludePatterns" -> "resourceIncludePatterns",
    "withResourceExcludePatterns" -> "resourceExcludePatterns",
    "withLinkStubs" -> "linkStubs",
    "withOptimize" -> "optimize",
    "withCheck" -> "check",
    "withCheckFatalWarnings" -> "checkFatalWarnings",
    "withTargetTriple" -> "targetTriple"
  ).map((method, property) => method -> s"`$property`")

  /** A configuration whose sources aren't in the imported build, e.g. `lazy val Benchmark = config("benchmark")`.
    *
    * @param id
    *   its name in the build files, `Benchmark`
    * @param name
    *   its name in sbt, `benchmark`
    */
  private[sbt] case class UnmappedConfiguration(id: String, name: String, sourceDirs: Seq[os.Path])

  /** sbt-build-extract exports only `Compile` and `Test`. Configurations without own sources are ignored. */
  private[sbt] def unmappedConfigurations(
      projectRoot: os.Path,
      projects: Seq[ProjectExport]
  ): Seq[UnmappedConfiguration] = {
    val buildCode = buildCodeLines(projectRoot).mkString("\n")
    val definition = """\bval\s+`?(\w+)`?\s*(?::\s*\w+\s*)?=\s*\(?\s*config\(\s*"([^"]+)"\s*\)""".r
    val defined = definition.findAllMatchIn(buildCode).map(m => m.group(1) -> m.group(2)).toSeq
    val integrationTest = Option.when("\\bIntegrationTest\\b".r.findFirstIn(buildCode).nonEmpty)("IntegrationTest" -> "it")
    val importedDirs = projects.flatMap(p => p.sourceDirs ++ p.testSourceDirs).map(os.Path(_)).distinct
    // the `src` directories, also the shared ones of cross projects
    val srcDirs = importedDirs.flatMap { dir =>
      Iterator.iterate(dir)(_ / os.up).takeWhile(_.segmentCount > 1).find(d => d.last == "test" && (d / os.up).last == "src").map(_ / os.up)
    }.distinct
    (defined ++ integrationTest).distinct.flatMap { (id, name) =>
      val sourceDirs = srcDirs
        .map(_ / name)
        .filter(dir => os.isDir(dir) && !importedDirs.exists(_.startsWith(dir)))
        .filter(dir => os.walk.stream(dir).exists(f => Set("scala", "java").contains(f.ext) && os.isFile(f)))
      Option.when(sourceDirs.nonEmpty)(UnmappedConfiguration(id, name, sourceDirs.sorted))
    }
  }

  private[sbt] def unmappedConfigurationWarning(projectRoot: os.Path, configuration: UnmappedConfiguration): String = {
    val dirs = configuration.sourceDirs.map { dir =>
      s"`${if dir.startsWith(projectRoot) then dir.subRelativeTo(projectRoot) else dir}`"
    }
    val (verb, modules) = if dirs.size == 1 then ("isn't", "a module for it") else ("aren't", "modules for them")
    s"The sbt configuration `${configuration.name}` can't be imported, so ${enumerate(dirs)} $verb in the build. " +
      s"Add $modules in deder.pkl yourself."
  }

  /** Settings that sbt-build-extract doesn't export. Looks for them in the build files, so the user knows to set them.
    * Settings of `configurations` are left out: there is no module to set them on.
    */
  private[sbt] def unmappedSettingsWarning(
      projectRoot: os.Path,
      configurations: Seq[UnmappedConfiguration] = Seq.empty
  ): Option[String] = {
    val buildCode = buildCodeLines(projectRoot)
    val configurationIds = configurations.map(_.id).toSet
    val usedSettings = for
      (setting, property) <- unmappedSettings
      // with its scope, e.g. `Compile / run / javaOptions`
      assignment = s"((?:\\w+\\s*/\\s*)*)\\b$setting\\s*(?::=|\\+=|\\+\\+=|~=)".r
      found <- buildCode.flatMap(assignment.findAllMatchIn)
      scope = found.group(1).split("/").map(_.trim).filter(_.nonEmpty).toSeq
      // `javaOptions` of tests are imported
      if !(setting == "javaOptions" && scope.lastOption.contains("Test"))
      if !scope.exists(configurationIds.contains)
    yield (scope :+ setting).mkString(" / ") -> property
    val used = usedSettings ++
      (if buildCode.exists(_.contains("nativeConfig")) then
         unmappedNativeOptions.filter((method, _) => buildCode.exists(_.matches(s".*\\b$method\\b.*")))
       else Seq.empty)
    Option.when(used.nonEmpty) {
      val settings = enumerate(used.map((setting, _) => s"`$setting`").distinct)
      val properties = enumerate(used.map((_, property) => property).distinct)
      s"The sbt build sets $settings, which can't be imported. Set $properties in deder.pkl yourself."
    }
  }

  private[sbt] def sourceFiltersWarning(projectRoot: os.Path): Option[String] = {
    val sources = "(unmanagedSources|sources)"
    val filter = "(includeFilter|excludeFilter)"
    val assignment = "\\s*(:=|~=|\\+=|-=)"
    val setting = s"(\\b$sources\\s*/\\s*$filter$assignment|\\b$filter\\s+in\\s+\\(?.*\\b$sources\\s*\\)?$assignment)".r
    val filters = buildCodeLines(projectRoot).flatMap(setting.findFirstIn).flatMap(filter.r.findFirstIn).distinct.sorted
    Option.when(filters.nonEmpty) {
      s"The sbt build sets ${enumerate(filters.map(f => s"`$f`"))} for its sources. Deder compiles all files in the source " +
        "directories, so move or delete those that sbt leaves out."
    }
  }

  private def enumerate(items: Seq[String]): String =
    if items.size < 3 then items.mkString(" and ") else s"${items.init.mkString(", ")} and ${items.last}"

  private[sbt] def generatedFilesWarning(filesCount: Int): Option[String] =
    Option.when(filesCount > 0) {
      s"Copied $filesCount files generated by the sbt build to `src_generated` and `resources_generated` directories. " +
        "They won't be updated when their generators change. To generate sources in Deder, see the Sourcegen plugin: " +
        "https://sake92.github.io/deder-plugins/plugins/sourcegen.html"
    }

  private def buildCodeLines(projectRoot: os.Path): Seq[String] = {
    // sbt 2 makes a `.sbt` directory
    def filesIn(dir: os.Path, ext: String) =
      if os.exists(dir) then os.list(dir).filter(f => f.ext == ext && os.isFile(f)) else Seq.empty
    (filesIn(projectRoot, "sbt") ++ filesIn(projectRoot / "project", "scala"))
      .flatMap(os.read.lines(_))
      .map(_.replaceFirst("//.*", ""))
  }

  private[sbt] def runSbtExportCommand(
      serverNotificationsLogger: ServerNotificationsLogger
  ): Seq[String] => Int = { sbtCmd =>
    ensureSbtVersion(os.pwd)
    runLogged(serverNotificationsLogger, sbtCmd)
  }

  private[sbt] def runLogged(serverNotificationsLogger: ServerNotificationsLogger, cmd: Seq[String]): Int = {
    val sbtProc = os.spawn(cmd, mergeErrIntoOut = true)
    try {
      // Nobody can answer sbt's questions. When a build fails to load and `CI` is set, it waits for "(r)etry, (q)uit...".
      sbtProc.stdin.close()
      var line = ""
      while {
        line = sbtProc.stdout.readLine()
        line != null
      } do {
        serverNotificationsLogger.add(ServerNotification.logInfo(line))
      }
      sbtProc.wrapped.waitFor()
    } finally {
      // Ensure sbt process is destroyed even if we're interrupted
      if sbtProc.wrapped.isAlive() then
        sbtProc.wrapped.destroy()
        sbtProc.wrapped.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        if sbtProc.wrapped.isAlive() then sbtProc.wrapped.destroyForcibly()
    }
  }

}
