package ba.sake.deder.importing.sbt

import ba.sake.deder.ServerNotification
import ba.sake.deder.ServerNotificationsLogger
import ba.sake.deder.importing.DederPklRenderer

class SbtImporter(
    serverNotificationsLogger: ServerNotificationsLogger,
    private[sbt] val runSbtExportCommand: Seq[String] => Int
) {

  def this(serverNotificationsLogger: ServerNotificationsLogger) =
    this(serverNotificationsLogger, SbtImporter.runSbtExportCommand(serverNotificationsLogger))

  private val sbtExportBuildVersion = "0.0.5"

  def doImport(): String = {
    SbtImporter.checkSbtVersion(os.pwd)
    dumpSbtBuild()
    val exportedSbtModules = readAndParseExportedModules()
    val analyzer = new SbtProjectAnalyzer(serverNotificationsLogger)
    val build = analyzer.analyze(exportedSbtModules)
    val pklContent = DederPklRenderer.render(build)
    val summary = analyzer.summary()
    summary.log(serverNotificationsLogger)
    SbtImporter.unmappedSettingsWarning(os.pwd).foreach { warning =>
      serverNotificationsLogger.add(ServerNotification.logWarning(warning))
    }
    pklContent
  }

  private def dumpSbtBuild() = {
    val exportDir = os.pwd / "target/build-export"
    if os.exists(exportDir) then os.remove.all(exportDir)
    os.makeDir.all(exportDir)

    val sbtCmd = SbtImporter.sbtExportCommand(os.pwd)
    val exportBuildStructurePluginSource =
      s"""addSbtPlugin("ba.sake" % "sbt-build-extract" % "$sbtExportBuildVersion")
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

  /** sbt-build-extract is only published for sbt 1. Without this check sbt fails with a long resolution error. */
  private[sbt] def checkSbtVersion(projectRoot: os.Path): Unit =
    configuredSbtVersion(projectRoot).filter(_.startsWith("2.")).foreach { version =>
      throw IllegalStateException(
        s"Importing sbt 2 builds is not supported yet: project/build.properties has sbt.version=$version. " +
          "If the build also works with sbt 1, set a 1.x version there, import, and change it back."
      )
    }

  private[sbt] def sbtExportCommand(projectRoot: os.Path): Seq[String] = {
    val executable = if scala.util.Properties.isWin then "sbt.bat" else "sbt"
    val version = Option.when(configuredSbtVersion(projectRoot).isEmpty)(s"-Dsbt.version=$DefaultSbtVersion")
    Seq(executable) ++ version ++ Seq("exportAllBuildStructures")
  }

  // sbt setting -> property in deder.pkl
  private val unmappedSettings = Seq("mainClass" -> "mainClass", "javaOptions" -> "jvmOptions")

  /** Settings that sbt-build-extract doesn't export. Looks for them in the build files, so the user knows to set them. */
  private[sbt] def unmappedSettingsWarning(projectRoot: os.Path): Option[String] = {
    def filesIn(dir: os.Path, ext: String) = if os.exists(dir) then os.list(dir).filter(_.ext == ext) else Seq.empty
    val buildCode = (filesIn(projectRoot, "sbt") ++ filesIn(projectRoot / "project", "scala"))
      .flatMap(os.read.lines(_))
      .map(_.replaceFirst("//.*", ""))
    val used = unmappedSettings.filter((setting, _) => buildCode.exists(_.matches(s".*\\b$setting\\s*(:=|\\+=|\\+\\+=).*")))
    Option.when(used.nonEmpty) {
      val settings = used.map((setting, _) => s"`$setting`").mkString(" and ")
      val properties = used.map((_, property) => s"`$property`").mkString(" and ")
      s"The sbt build sets $settings, which can't be imported. Set $properties in deder.pkl yourself."
    }
  }

  private[sbt] def runSbtExportCommand(
      serverNotificationsLogger: ServerNotificationsLogger
  ): Seq[String] => Int = { sbtCmd =>
    val sbtProc = os.spawn(sbtCmd, mergeErrIntoOut = true)
    try {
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
