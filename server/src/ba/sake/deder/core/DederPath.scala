package ba.sake.deder.core

import ba.sake.deder.plugin.Hashable

import ba.sake.deder.plugin.internal.HashUtils

import ba.sake.tupson.JsonRW
import scala.util.control.NonFatal

// project-root relative path
case class DederPath(path: os.SubPath) {
  def absPath: os.Path =
    DederGlobals.projectRootDir / path
}

object DederPath {
  def apply(relPath: String): DederPath =
    DederPath(os.SubPath(relPath))

  def apply(absPath: os.Path): DederPath =
    DederPath(absPath.subRelativeTo(DederGlobals.projectRootDir))

  given Hashable[DederPath] with {
    def hash(value: DederPath): String =
      val finalPath = value.absPath
      // Bind the path to the content hash: renaming a file with unchanged content
      // must still change the hash. Otherwise tasks whose results are path sets
      // (sourceFiles, resources) keep identical output hashes and downstream cached
      // tasks (compile) never invalidate — stale diagnostics referencing the old
      // file name get replayed forever.
      if os.exists(finalPath) then
        HashUtils.hashStr(s"${value.path.toString}=${Hashable[os.Path].hash(finalPath)}")
      else ""
  }

  given JsonRW[DederPath] =
    JsonRW[String].bimap { str =>
      try DederPath(os.SubPath(str.split("/").toIndexedSeq))
      catch case NonFatal(_) => DederPath(os.Path(str))
    }(_.path.toString)

}
