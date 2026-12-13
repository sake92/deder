package ba.sake.deder.deps

import dependency.parser.DependencyParser
import dependency.{AnyDependency, CovariantSet, ScalaParameters, Dependency as CoursierDependency}
import ba.sake.tupson.JsonRW
import dependency.Module

case class Dependency(
    coursierDep: AnyDependency,
    scalaParameters: ScalaParameters
) {
  def applied: CoursierDependency =
    coursierDep.applyParams(scalaParameters)
  def exclude(modules: Module*): Dependency =
    copy(coursierDep = coursierDep.copy(exclude = CovariantSet.from(modules)))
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
    val scalaParameters = ScalaParameters(scalaVersion).copy(platform = platform)
    Dependency(coursierDep, scalaParameters)

  private case class DependencyJson(coursierDep: String, scalaVersion: String, platform: Option[String] = None)
      derives JsonRW

  given JsonRW[Dependency] =
    JsonRW[DependencyJson].emap { json =>
      try Right(make(json.coursierDep, json.scalaVersion, json.platform))
      catch case e: IllegalArgumentException => Left(e.getMessage)
    } { value =>
      DependencyJson(value.coursierDep.toString, value.scalaParameters.scalaVersion, value.scalaParameters.platform)
    }
}
