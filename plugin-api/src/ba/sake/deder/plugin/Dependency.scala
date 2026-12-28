package ba.sake.deder.plugin

import ba.sake.tupson.JsonRW
import ba.sake.deder.plugin.internal.DataClass

/** A dependency declaration in Coursier syntax, e.g. `"org.example::lib:1.0"` or
  * `"org.example:lib:1.0,exclude=org.other%other"`, with the Scala version and platform used to expand `::`.
  * Deder validates the declaration when it fetches the dependency.
  */
final class Dependency private (
    val declaration: String,
    val scalaVersion: String,
    val platform: Option[String]
) extends DataClass {

  /** The Scala platform suffix used for `::` dependencies, e.g. `Some("sjs1")`. None means JVM. */
  def withPlatform(platform: Option[String]): Dependency =
    new Dependency(declaration, scalaVersion, platform)

  protected def fields: Product = (declaration, scalaVersion, platform)

  override def toString: String = s"Dependency($declaration, $scalaVersion, $platform)"
}

object Dependency {

  /** A JVM dependency. */
  def apply(declaration: String, scalaVersion: String): Dependency =
    new Dependency(declaration, scalaVersion, None)

  // JSON shape of a Dependency (stored in task results). Private, so it is not part of the binary API.
  private final case class DependencyJson(declaration: String, scalaVersion: String, platform: Option[String])
      derives JsonRW

  given dependencyJsonRW: JsonRW[Dependency] =
    JsonRW[DependencyJson].bimap(json => Dependency(json.declaration, json.scalaVersion).withPlatform(json.platform))(
      dep => DependencyJson(dep.declaration, dep.scalaVersion, dep.platform)
    )
}

/** Maven coordinates of a published artifact. */
final class ArtifactCoordinates private (val groupId: String, val artifactId: String, val version: String) extends DataClass {

  protected def fields: Product = (groupId, artifactId, version)

  override def toString: String = s"$groupId:$artifactId:$version"
}

object ArtifactCoordinates {
  def apply(groupId: String, artifactId: String, version: String): ArtifactCoordinates =
    new ArtifactCoordinates(groupId, artifactId, version)
}
