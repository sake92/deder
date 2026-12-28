package ba.sake.deder.deps

import dependency.api.ops.*

/** `forcedVersions`: library versions that win over declared ones, BOMs and what other libraries ask for. */
object ForcedVersions {

  /** `org:name:version` of the declarations. The last one of a library wins, so a module can override its template. */
  def coordinates(declarations: Seq[String], scalaVersion: String, platform: Option[String]): Seq[String] = {
    val all = declarations.map { declaration =>
      val dep = Dependency.make(declaration, scalaVersion, platform).applied
      if dep.version.isEmpty then
        throw new IllegalArgumentException(
          s"`$declaration` in `forcedVersions` has no version, add it: `$declaration:1.2.3`"
        )
      if dep.exclude.nonEmpty || dep.userParams.nonEmpty then
        throw new IllegalArgumentException(
          s"`$declaration` in `forcedVersions` can only have a version. Put exclusions and other options in `deps`."
        )
      s"${dep.module.organization}:${dep.module.name}:${dep.version}"
    }
    firstOfEach(all.reverse).reverse
  }

  /** Keeps the first version of each library. */
  def firstOfEach(coordinates: Seq[String]): Seq[String] =
    coordinates.distinctBy(split(_)._1)

  /** Attaches the forced versions to the dependencies, and changes the versions of the ones that are forced. */
  def applyTo(dependencies: Seq[Dependency], forcedVersions: Seq[String]): Seq[Dependency] = {
    val versions = forcedVersions.map(split).toMap
    dependencies.map { d =>
      val version = versions.getOrElse(Boms.moduleName(d), d.coursierDep.version)
      d.copy(coursierDep = d.coursierDep.copy(version = version), forcedVersions = forcedVersions)
    }
  }

  /** `org:name` and the version. */
  private def split(coordinate: String): (String, String) = {
    val Array(org, name, version) = coordinate.split(":", 3): @unchecked
    s"$org:$name" -> version
  }
}
