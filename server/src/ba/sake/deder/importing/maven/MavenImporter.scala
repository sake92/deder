package ba.sake.deder.importing.maven

import ba.sake.deder.{DederGlobals, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.importing.ImportSummary

/** Imports a Maven build: runs `mvn help:effective-pom` and maps the effective POMs to Deder modules. */
class MavenImporter(
    serverNotificationsLogger: ServerNotificationsLogger,
    private[maven] val runMaven: (Seq[String], os.Path) => Int
) {

  def this(serverNotificationsLogger: ServerNotificationsLogger) =
    this(serverNotificationsLogger, MavenImporter.runMaven(serverNotificationsLogger))

  def doImport(): String = {
    val projectRoot = DederGlobals.projectRootDir
    val effectivePom = os.temp(prefix = "deder-effective-pom-", suffix = ".xml")
    try {
      val cmd = MavenImporter.mavenCommand(projectRoot) ++ Seq(
        "-B",
        "-q",
        s"org.apache.maven.plugins:maven-help-plugin:${MavenImporter.HelpPluginVersion}:effective-pom",
        s"-Doutput=$effectivePom"
      )
      val exitCode = runMaven(cmd, projectRoot)
      if exitCode != 0 then
        throw new IllegalStateException(s"'${cmd.mkString(" ")}' failed with exit code $exitCode.")
      importEffectivePom(os.read(effectivePom), projectRoot)
    } finally os.remove(effectivePom)
  }

  private[maven] def importEffectivePom(xml: String, projectRoot: os.Path): String = {
    val projects = EffectivePom.parse(xml)
    val analyzer = new MavenProjectAnalyzer(projectRoot)
    val build = analyzer.analyze(projects)
    if build.modules.isEmpty then
      throw new IllegalStateException("No Maven modules with sources found (only `pom` packaging?)")
    analyzer.warnings.foreach(w => serverNotificationsLogger.add(ServerNotification.logWarning(w)))
    ImportSummary(
      modulesImported = build.modules.size * 2,
      moduleGroups = build.modules.size,
      dependenciesMapped = analyzer.dependenciesMapped,
      depsFiltered = analyzer.dependenciesFiltered,
      depsSkipped = analyzer.dependenciesSkipped,
      errors = Seq.empty
    ).log(serverNotificationsLogger)
    MavenPklRenderer.render(build)
  }
}

object MavenImporter {

  private[maven] val HelpPluginVersion = "3.5.1"

  /** The project's Maven wrapper if it has one, `mvn` otherwise. */
  private[maven] def mavenCommand(projectRoot: os.Path): Seq[String] = {
    val isWin = scala.util.Properties.isWin
    val wrapper = projectRoot / (if isWin then "mvnw.cmd" else "mvnw")
    if os.exists(wrapper) then Seq(wrapper.toString)
    else Seq(if isWin then "mvn.cmd" else "mvn")
  }

  private def runMaven(serverNotificationsLogger: ServerNotificationsLogger): (Seq[String], os.Path) => Int = {
    (cmd, cwd) =>
      val proc = os.spawn(cmd, cwd = cwd, mergeErrIntoOut = true)
      try {
        var line = ""
        while {
          line = proc.stdout.readLine()
          line != null
        } do serverNotificationsLogger.add(ServerNotification.logInfo(line))
        proc.wrapped.waitFor()
      } finally {
        if proc.wrapped.isAlive() then
          proc.wrapped.destroy()
          proc.wrapped.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
          if proc.wrapped.isAlive() then proc.wrapped.destroyForcibly()
      }
  }
}
