package ba.sake.deder.core

import java.nio.file.{Files, InvalidPathException, Path}
import scala.util.Properties

object ExecutableUtils {

  /** Finds an executable on `PATH` without running it, like `which`. On Windows it also tries the `PATHEXT`
    * extensions, so `sbt` finds `sbt.bat`.
    *
    * Prefer this to probing with `os.proc(name, "--version")`: starting a missing program throws, and os-lib's
    * shutdown hooks then print uncaught `IOException`s.
    */
  def findOnPath(name: String): Option[os.Path] = {
    val dirs = sys.env.get("PATH").toSeq.flatMap(_.split(java.io.File.pathSeparator)).filter(_.nonEmpty)
    val names =
      if Properties.isWin then
        val extensions = sys.env.getOrElse("PATHEXT", ".COM;.EXE;.BAT;.CMD").split(";").filter(_.nonEmpty)
        name +: extensions.toSeq.map(name + _)
      else Seq(name)
    dirs.iterator
      .flatMap(dir => names.iterator.flatMap(n => resolve(dir, n)))
      .find(p => Files.isRegularFile(p) && Files.isExecutable(p))
      .map(os.Path(_))
  }

  private def resolve(dir: String, name: String): Option[Path] =
    try Some(Path.of(dir, name).toAbsolutePath)
    catch case _: InvalidPathException => None
}
