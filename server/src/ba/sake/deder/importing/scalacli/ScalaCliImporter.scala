package ba.sake.deder.importing.scalacli

import scala.util.control.NonFatal
import ba.sake.tupson.parseJson
import ba.sake.deder.core.{DederGlobals, ServerNotification, ServerNotificationsLogger}

/** Imports a Scala CLI project: runs `scala-cli --power export --json` and maps it to a module and a test module.
  *
  * Deder's sources are whole directories, so when main and test code share one (e.g. `Foo.test.scala` next to
  * `Foo.scala`) the files have to move into `src/` and `test/`. Without `moveFiles` the import only lists the moves.
  */
class ScalaCliImporter(
    serverNotificationsLogger: ServerNotificationsLogger,
    private[scalacli] val runCommand: (Seq[String], os.Path) => Int
) {

  def this(serverNotificationsLogger: ServerNotificationsLogger) =
    this(serverNotificationsLogger, ScalaCliImporter.runCommand(serverNotificationsLogger))

  def doImport(moveFiles: Boolean): String = {
    val root = DederGlobals.projectRootDir
    val exported = exportProject(root)
    val project = ScalaCliProject.analyze(exported, root)
    project.warnings.foreach(w => serverNotificationsLogger.add(ServerNotification.logWarning(w)))
    if project.moves.nonEmpty then {
      val list = project.moves.map((from, to) => s"  ${from.relativeTo(root)} -> ${to.relativeTo(root)}").mkString("\n")
      if !moveFiles then
        throw new IllegalStateException(
          s"""Deder needs main and test code in separate directories, so these files would move:
             |$list
             |Re-run with --move-files to move them (with `git mv` when they are tracked by git).""".stripMargin
        )
      serverNotificationsLogger.add(ServerNotification.logWarning(s"Moving files into ${ScalaCliProject.MainDir}/ and ${ScalaCliProject.TestDir}/:\n$list"))
      ScalaCliImporter.move(project.moves, root, runCommand)
    }
    ScalaCliProject.render(project)
  }

  private def exportProject(root: os.Path): ScalaCliExport = {
    val outDir = os.temp.dir(prefix = "deder-scala-cli-export-")
    try {
      val cmd = ScalaCliImporter.scalaCliCommand ++ Seq("--power", "export", ".", "--json", s"--output=${outDir / "out"}")
      val exitCode = runCommand(cmd, root)
      if exitCode != 0 then throw new IllegalStateException(s"'${cmd.mkString(" ")}' failed with exit code $exitCode.")
      os.read(outDir / "out" / "export.json").parseJson[ScalaCliExport]
    } finally os.remove.all(outDir)
  }
}

object ScalaCliImporter {

  /** `scala-cli`, or `scala`, which is Scala CLI since Scala 3.5. */
  private[scalacli] def scalaCliCommand: Seq[String] = {
    val onPath = (name: String) =>
      sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists { dir =>
        val exe = if scala.util.Properties.isWin then Seq(s"$name.bat", s"$name.exe", s"$name.cmd") else Seq(name)
        exe.exists(e => java.nio.file.Files.isExecutable(java.nio.file.Paths.get(dir, e)))
      }
    if onPath("scala-cli") then Seq("scala-cli") else Seq("scala")
  }

  /** Moves the files, with `git mv` for those tracked by git, so the history follows them. */
  private[scalacli] def move(
      moves: Seq[(os.Path, os.Path)],
      root: os.Path,
      runCommand: (Seq[String], os.Path) => Int
  ): Unit =
    moves.foreach { (from, to) =>
      if os.exists(to) then throw new IllegalStateException(s"Can't move ${from.relativeTo(root)}: $to already exists")
      os.makeDir.all(to / os.up)
      val tracked =
        try os.proc("git", "ls-files", "--error-unmatch", from.toString).call(cwd = root, check = false, stderr = os.Pipe).exitCode == 0
        catch case NonFatal(_) => false
      if !tracked || runCommand(Seq("git", "mv", from.toString, to.toString), root) != 0 then os.move(from, to)
    }
    // directories the moves left empty
    moves.map(_._1 / os.up).distinct.sortBy(-_.segmentCount).foreach { dir =>
      var d = dir
      while d != root && d.startsWith(root) && os.isDir(d) && os.list(d).isEmpty do {
        os.remove(d)
        d = d / os.up
      }
    }

  private def runCommand(serverNotificationsLogger: ServerNotificationsLogger): (Seq[String], os.Path) => Int = {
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
