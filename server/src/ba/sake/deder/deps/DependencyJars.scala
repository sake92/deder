package ba.sake.deder.deps

import ba.sake.tupson.JsonRW
import ba.sake.deder.core.{*, given}
import ba.sake.deder.plugin.Hashable
import ba.sake.deder.plugin.internal.HashUtils

/** Resolved dependency JARs, hashed so that a cached task depending on them reruns when a JAR changes on disk.
  *
  * Dependency coordinates are not enough: a SNAPSHOT that coursier re-downloads, or a version republished to the local
  * `~/.m2`, changes the JAR but not its coordinates. A release JAR in the coursier cache never changes, so it is hashed
  * by its path inside the cache (cheap, and the same on every machine); any other JAR is hashed by its contents.
  */
case class DependencyJars(files: Seq[os.Path]) derives JsonRW

object DependencyJars {

  private lazy val coursierCacheDir: os.Path = os.Path(coursierapi.Cache.create().getLocation.getAbsoluteFile)

  given dependencyJarsHashable: Hashable[DependencyJars] =
    value => HashUtils.hashStr(value.files.map(hashFile(_, coursierCacheDir)).mkString("-"))

  /** Package-visible for tests. */
  private[deps] def hashFile(file: os.Path, coursierCacheDir: os.Path): String =
    if isImmutable(file, coursierCacheDir) then HashUtils.hashStr(file.relativeTo(coursierCacheDir).toString)
    else HashUtils.hashPath(file)

  /** A release artifact in the coursier cache. SNAPSHOTs live in a `<version>-SNAPSHOT` directory. */
  private def isImmutable(file: os.Path, coursierCacheDir: os.Path): Boolean =
    file.startsWith(coursierCacheDir) && !(file / os.up).last.endsWith("SNAPSHOT") && !file.last.contains("SNAPSHOT")
}
