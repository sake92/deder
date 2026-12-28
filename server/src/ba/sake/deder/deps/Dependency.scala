package ba.sake.deder.deps

import dependency.parser.DependencyParser
import dependency.{AnyDependency, CovariantSet, ScalaParameters, Dependency as CoursierDependency}
import ba.sake.tupson.JsonRW
import dependency.Module

case class Dependency(
    coursierDep: AnyDependency,
    scalaParameters: ScalaParameters,
    // `org:name:version` of the BOMs to resolve this dependency with. They apply to the whole resolution.
    boms: Seq[String] = Seq.empty,
    // `org:name:version` that win over all other versions. They apply to the whole resolution.
    forcedVersions: Seq[String] = Seq.empty
) {
  def applied: CoursierDependency =
    coursierDep.applyParams(scalaParameters)

  def classifier: Option[String] = param("classifier")
  def artifactType: Option[String] = param("type")
  def artifactExtension: Option[String] = param("ext")

  /** The value of a `,name=value` parameter in the declaration. */
  private def param(name: String): Option[String] =
    coursierDep.userParams.collectFirst { case (`name`, Some(value)) => value }

  /** Adds `modules` to the exclusions, keeping the ones already declared (`,exclude=...`). */
  def exclude(modules: Module*): Dependency =
    copy(coursierDep = coursierDep.copy(exclude = CovariantSet.from(coursierDep.exclude.toSeq ++ modules)))
}

object Dependency {
  def make(declaration: String, scalaVersion: String, platform: Option[String] = None): Dependency =
    val coursierDep = DependencyParser
      .parse(declaration)
      .toOption
      .getOrElse(
        throw new IllegalArgumentException(
          s"Invalid dependency declaration '${declaration}' for scalaVersion='${scalaVersion}'"
        )
      )
    // coursier's Java API has no way to pass `url` on, so it would be dropped silently
    if coursierDep.userParams.exists(_._1 == "url") then
      throw new IllegalArgumentException(
        s"`,url=` in dependency '${declaration}' is not supported. " +
          "For a JAR that isn't in a repository, put it in the project and list it in the module's `jars`, " +
          "or publish it to a repository."
      )
    val scalaParameters = ScalaParameters(scalaVersion).copy(platform = platform)
    Dependency(coursierDep, scalaParameters)

  private case class DependencyJson(
      coursierDep: String,
      scalaVersion: String,
      platform: Option[String] = None,
      boms: Seq[String] = Seq.empty,
      forcedVersions: Seq[String] = Seq.empty
  ) derives JsonRW

  given JsonRW[Dependency] =
    JsonRW[DependencyJson].emap { json =>
      try
        Right(
          make(json.coursierDep, json.scalaVersion, json.platform)
            .copy(boms = json.boms, forcedVersions = json.forcedVersions)
        )
      catch case e: IllegalArgumentException => Left(e.getMessage)
    } { value =>
      DependencyJson(
        value.coursierDep.toString,
        value.scalaParameters.scalaVersion,
        value.scalaParameters.platform,
        value.boms,
        value.forcedVersions
      )
    }
}
