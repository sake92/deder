package ba.sake.deder.importing

import scala.util.control.NonFatal
import ba.sake.deder.importing.common.{ImportBuildTool, ImportingUtils, DederPklRenderer}
import ba.sake.deder.core.{DederGlobals, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.importing.maven.MavenImporter
import ba.sake.deder.importing.scalacli.ScalaCliImporter
import ba.sake.deder.importing.sbt.SbtImporter

class Importer(
    serverNotificationsLogger: ServerNotificationsLogger
) {

  def doImport(from: Option[ImportBuildTool], moveFiles: Boolean = false): Unit = {
    val resolvedFrom = from match {
      case Some(bt) => bt
      case None =>
        ImportingUtils.detectBuildTool() match {
          case Some(bt) => bt
          case None =>
            throw new IllegalArgumentException(
              "No supported build file detected: sbt (`build.sbt`), Maven (`pom.xml`) and Scala CLI (`project.scala`) " +
                "are supported. You can also specify the build tool explicitly with `--from sbt`, `--from maven` or " +
                "`--from scala-cli`."
            )
        }
    }

    serverNotificationsLogger.add(ServerNotification.logInfo(s"Starting build import from '${resolvedFrom.cliName}'..."))

    val pklContent = resolvedFrom match {
      case ImportBuildTool.sbt =>
        val sbtImporter = new SbtImporter(serverNotificationsLogger)
        sbtImporter.doImport()
      case ImportBuildTool.maven =>
        new MavenImporter(serverNotificationsLogger).doImport()
      case ImportBuildTool.scalacli =>
        new ScalaCliImporter(serverNotificationsLogger).doImport(moveFiles)
    }

    // Safe write: backup existing deder.pkl only after content is ready
    val targetPath = DederGlobals.projectRootDir / "deder.pkl"
    if os.exists(targetPath) then {
      val backupPath = ImportingUtils.findNextBackupPath()
      os.copy(targetPath, backupPath)
      serverNotificationsLogger.add(
        ServerNotification.logInfo(s"Backed up existing deder.pkl to ${backupPath.last}")
      )
    }
    os.write.over(targetPath, pklContent)

    // deder.pkl amends the Deder config package, declared in PklProject; an existing one is kept as is
    val pklProjectPath = DederGlobals.projectRootDir / "PklProject"
    if !os.exists(pklProjectPath) then {
      os.write(pklProjectPath, DederPklRenderer.pklProject())
      serverNotificationsLogger.add(
        ServerNotification.logInfo(s"Created PklProject, with the Deder config package ${DederPklRenderer.ConfigVersion}")
      )
      if !DederPklRenderer.IsRelease then
        serverNotificationsLogger.add(
          ServerNotification.logWarning(
            s"This Deder server (${DederGlobals.version}) is not a release: check the Deder config version in PklProject"
          )
        )
    }

    ignoreOutput(DederGlobals.projectRootDir)

    serverNotificationsLogger.add(ServerNotification.logInfo(s"Build import from '${resolvedFrom.cliName}' succeeded."))
  }

  /** `.deder` has all build output, so a Git repository should ignore it. */
  private[importing] def ignoreOutput(projectRoot: os.Path): Unit = {
    // 0 if it's ignored, 1 if not, 128 if this is not a Git repository
    val exitCode =
      try os.proc("git", "check-ignore", "-q", ".deder/out").call(cwd = projectRoot, check = false, stderr = os.Pipe).exitCode
      catch case NonFatal(_) => 128 // no Git
    if exitCode == 1 then {
      val gitignore = projectRoot / ".gitignore"
      val existing = if os.exists(gitignore) then os.read(gitignore) else ""
      val separator = if existing.isEmpty || existing.endsWith("\n") then "" else "\n"
      os.write.append(gitignore, s"$separator.deder/\n")
      serverNotificationsLogger.add(ServerNotification.logInfo("Added .deder/ to .gitignore"))
    }
  }
}
