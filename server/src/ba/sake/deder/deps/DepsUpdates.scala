package ba.sake.deder.deps

import scala.util.control.NonFatal
import ox.{supervised, forkUser}
import dependency.api.ops.*
import ba.sake.tupson.JsonRW
import ba.sake.deder.{ErrorMessages, PlainTextWritable}

/** A declared dependency with newer versions available. `name` is how it's declared without the version, e.g.
  * `com.lihaoyi::os-lib`, or `scalaVersion`. `artifact` is the resolved `org:name`, with the Scala suffix.
  */
case class DepUpdate(name: String, artifact: String, current: String, updates: AvailableUpdates) derives JsonRW

case class DepsUpdates(module: String, updates: Seq[DepUpdate]) derives JsonRW

object DepsUpdates {

  /** What to check: a label for the declaration in `deder.pkl` (or `scalaVersion`), and its applied coordinates. */
  case class Declared(name: String, org: String, artifactName: String, version: String)

  object Declared {
    def apply(declaration: String, dependency: Dependency): Declared = {
      val module = dependency.applied.toCs.getModule
      val version = dependency.applied.version
      // `com.lihaoyi::os-lib:0.11.4,exclude=...` is shown as `com.lihaoyi::os-lib`
      val label = declaration.takeWhile(_ != ',').stripSuffix(version).stripSuffix(":").stripSuffix(":")
      Declared(label, module.getOrganization, module.getName, version)
    }

    /** Checked through the compiler artifact, which is published for every Scala version. */
    def scala(scalaVersion: String): Declared =
      if scalaVersion.startsWith("3.") then Declared("scalaVersion", "org.scala-lang", "scala3-compiler_3", scalaVersion)
      else Declared("scalaVersion", "org.scala-lang", "scala-compiler", scalaVersion)
  }

  /** Skips declarations whose version can't be compared or bumped: a direct URL, a range like `[1.0,2.0)` or
    * `latest.release`, or a branch name like JitPack's `master`.
    */
  def isCheckable(declaration: String, version: String): Boolean =
    !declaration.contains(",url=") && version.headOption.exists(_.isDigit) && !version.contains("+") &&
      !version.contains(",")

  /** Returns the updates and a warning for each dependency whose versions couldn't be listed. */
  def find(
      module: String,
      declared: Seq[Declared],
      availableVersions: (String, String) => Seq[String]
  ): (DepsUpdates, Seq[String]) = {
    val results = supervised {
      declared.distinct
        .map { d =>
          forkUser {
            try
              val updates = VersionUpdates.find(d.version, availableVersions(d.org, d.artifactName))
              Right(DepUpdate(d.name, s"${d.org}:${d.artifactName}", d.version, updates))
            catch case NonFatal(e) => Left(s"Could not list versions of `${d.name}`: ${ErrorMessages.describe(e)}")
          }
        }
        .map(_.join())
    }
    val updates = results.collect { case Right(u) if !u.updates.isEmpty => u }
    (DepsUpdates(module, updates), results.collect { case Left(warning) => warning })
  }

  given PlainTextWritable[DepsUpdates] with
    def write(value: DepsUpdates): String =
      if value.updates.isEmpty then "No updates found."
      else {
        val nameWidth = value.updates.map(_.name.length).max
        val versionWidth = value.updates.map(_.current.length).max
        value.updates
          .map { u =>
            val groups = Seq("patch" -> u.updates.patch, "minor" -> u.updates.minor, "major" -> u.updates.major)
              .collect { case (group, Some(version)) => s"$group $version" }
            s"${u.name.padTo(nameWidth, ' ')}  ${u.current.padTo(versionWidth, ' ')}  →  ${groups.mkString(", ")}"
          }
          .mkString("\n")
      }
}
