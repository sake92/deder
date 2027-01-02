package ba.sake.deder.importing.sbt

import ba.sake.deder.importing.common.DederPklRenderer
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

class SbtImporter(
    serverNotificationsLogger: ServerNotificationsLogger,
    private[sbt] val runSbtExportCommand: Seq[String] => Int
) {

  def this(serverNotificationsLogger: ServerNotificationsLogger) =
    this(serverNotificationsLogger, SbtImporter.runSbtExportCommand(serverNotificationsLogger))

  private val sbtExportBuildVersion = "0.3.0+4-0e46f963-SNAPSHOT"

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
    val projects = exportedSbtModules.map(_.payload).filterNot(_.isSbtPlugin)
    val warnings = SbtImporter.unmappedSettingsWarning(os.pwd, hasMainClass = projects.exists(_.main.mainClass.nonEmpty)) ++
      SbtImporter.unsupportedConfigurationWarnings(os.pwd, projects) ++
      SbtImporter.testArgumentsWarning(projects) ++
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

  /** About configurations with their own sources that don't become modules, one warning for each. */
  private[sbt] def unsupportedConfigurationWarnings(projectRoot: os.Path, projects: Seq[ProjectExport]): Seq[String] =
    projects.flatMap(_.unsupportedConfigurations).groupBy(_.name).toSeq.sortBy(_._1).map { (name, configurations) =>
      val dirs = configurations
        .flatMap(_.sourceDirs)
        .distinct
        .map(os.Path(_))
        .filter(dir => os.isDir(dir) && os.walk.stream(dir).exists(f => Set("scala", "java").contains(f.ext) && os.isFile(f)))
        .sorted
        .map(dir => s"`${if dir.startsWith(projectRoot) then dir.subRelativeTo(projectRoot) else dir}`")
      val (verb, modules) = if dirs.size == 1 then ("isn't", "a module for it") else ("aren't", "modules for them")
      s"The sbt configuration `$name` can't be imported, so ${enumerate(dirs)} $verb in the build. Add $modules in deder.pkl yourself."
    }

  /** Settings that sbt-build-extract doesn't export. Looks for them in the build files, so the user knows to set them.
    *
    * @param hasMainClass
    *   whether the export has a main class, then it's usually the same one in `assembly`
    */
  private[sbt] def unmappedSettingsWarning(projectRoot: os.Path, hasMainClass: Boolean): Option[String] = {
    val buildCode = buildCodeLines(projectRoot)
    val assemblyMainClass = Option.when(!hasMainClass && buildCode.exists(_.matches(""".*\bassembly\s*/\s*mainClass\s*:=.*""")))(
      "assembly / mainClass" -> "`mainClass`"
    )
    val used = assemblyMainClass.toSeq ++
      (if buildCode.exists(_.contains("nativeConfig")) then
         unmappedNativeOptions.filter((method, _) => buildCode.exists(_.matches(s".*\\b$method\\b.*")))
       else Seq.empty)
    Option.when(used.nonEmpty) {
      val settings = enumerate(used.map((setting, _) => s"`$setting`"))
      val properties = enumerate(used.map((_, property) => property))
      s"The sbt build sets $settings, which can't be imported. Set $properties in deder.pkl yourself."
    }
  }

  /** deder.pkl has no setting for them. */
  private[sbt] def testArgumentsWarning(projects: Seq[ProjectExport]): Option[String] = {
    val projectsByArguments = projects
      .flatMap(p => p.importedConfigurations.filterNot(_.skip).flatMap(_.testArguments).map(_.arguments.mkString(" ") -> p.id))
      .groupMap(_._1)(_._2)
      .toSeq
      .sortBy(_._1)
    Option.when(projectsByArguments.nonEmpty) {
      val arguments = projectsByArguments.map((arguments, ids) => s"`$arguments` (${ids.distinct.sorted.mkString(", ")})")
      s"The sbt build passes arguments to test frameworks: ${enumerate(arguments)}. They can't be set in deder.pkl, pass them " +
        s"yourself: `deder exec -t test -- -- ${projectsByArguments.head._1}`, see " +
        "https://sake92.github.io/deder/reference/testing.html#framework-arguments"
    }
  }

  private[sbt] def sourceFiltersWarning(projectRoot: os.Path): Option[String] = {
    val sources = "(unmanagedSources|sources)"
    val filter = "(includeFilter|excludeFilter)"
    val assignment = "\\s*(:=|~=|\\+=|-=)"
    val setting = s"(\\b$sources\\s*/\\s*$filter$assignment|\\b$filter\\s+in\\s+\\(?.*\\b$sources\\s*\\)?$assignment)".r
    // not `Compile / doc / sources`, that is only for Scaladoc
    val replaced = s"\\b(Compile|Test)\\s*/\\s*$sources\\s*(:=|~=|-=|--=)".r
    val lines = buildCodeLines(projectRoot)
    val filters = (lines.flatMap(setting.findFirstIn).flatMap(filter.r.findFirstIn) ++
      lines.flatMap(replaced.findFirstMatchIn).map(_.group(2))).distinct.sorted
    Option.when(filters.nonEmpty) {
      s"The sbt build sets ${enumerate(filters.map(f => s"`$f`"))} for its sources, which can leave some out. Deder compiles all files in the source " +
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
