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
    val platform: Option[String],
    /** `org:name:version` of the BOMs that choose the versions of transitive dependencies. */
    val boms: Seq[String]
) extends DataClass {

  /** The Scala platform suffix used for `::` dependencies, e.g. `Some("sjs1")`. None means JVM. */
  def withPlatform(platform: Option[String]): Dependency =
    new Dependency(declaration, scalaVersion, platform, boms)

  /** BOMs as `org:name:version`. They apply to everything resolved together with this dependency. */
  def withBoms(boms: Seq[String]): Dependency =
    new Dependency(declaration, scalaVersion, platform, boms)

  protected def fields: Product = (declaration, scalaVersion, platform, boms)

  override def toString: String = s"Dependency($declaration, $scalaVersion, $platform, $boms)"
}

object Dependency {

  /** A JVM dependency. */
  def apply(declaration: String, scalaVersion: String): Dependency =
    new Dependency(declaration, scalaVersion, None, Seq.empty)

  // JSON shape of a Dependency (stored in task results). Private, so it is not part of the binary API.
  private final case class DependencyJson(
      declaration: String,
      scalaVersion: String,
      platform: Option[String],
      boms: Seq[String] = Seq.empty
  ) derives JsonRW

  given dependencyJsonRW: JsonRW[Dependency] =
    JsonRW[DependencyJson].bimap(json =>
      Dependency(json.declaration, json.scalaVersion).withPlatform(json.platform).withBoms(json.boms)
    )(dep => DependencyJson(dep.declaration, dep.scalaVersion, dep.platform, dep.boms))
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
