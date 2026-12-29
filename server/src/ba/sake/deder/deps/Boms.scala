package ba.sake.deder.deps

import dependency.api.ops.*
import ba.sake.deder.core.ServerNotificationsLogger

/** BOMs (`bomDeps`): POMs that list library versions, used to fill in missing versions and to pick the versions of
  * transitive dependencies.
  */
object Boms {

  /** `org:name:version` of the declared BOMs. */
  def coordinates(declarations: Seq[String], scalaVersion: String): Seq[String] =
    declarations.map { declaration =>
      val bom = Dependency.make(declaration, scalaVersion).applied
      if bom.version.isEmpty then
        throw new IllegalArgumentException(s"BOM `$declaration` in `bomDeps` has no version, add it: `$declaration:1.2.3`")
      s"${bom.module.organization}:${bom.module.name}:${bom.version}"
    }

  /** Attaches the BOMs to the dependencies, and fills in the versions that are not declared. */
  def applyTo(
      dependencies: Seq[Dependency],
      boms: Seq[String],
      resolver: DependencyResolverApi,
      notifications: Option[ServerNotificationsLogger]
  ): Seq[Dependency] = {
    val withBoms = dependencies.map(_.copy(boms = boms))
    val missing = withBoms.filter(_.applied.version.isEmpty)
    if missing.isEmpty then withBoms
    else {
      val versions = if boms.isEmpty then Map.empty else resolver.managedVersions(missing, notifications)
      val unmanaged = missing.filterNot(d => versions.contains(moduleName(d)))
      if unmanaged.nonEmpty then {
        val names = unmanaged.map(d => s"`${moduleName(d)}`").distinct.mkString(", ")
        val hint =
          if boms.isEmpty then "Add a version, or a BOM that has it to `bomDeps`."
          else s"Not found in `bomDeps` either (${boms.mkString(", ")}), so add a version."
        throw new IllegalArgumentException(s"No version declared for $names. $hint")
      }
      withBoms.map { d =>
        if d.applied.version.isEmpty then d.copy(coursierDep = d.coursierDep.copy(version = versions(moduleName(d))))
        else d
      }
    }
  }

  /** `org:name`, with the Scala and platform suffix. */
  private[deps] def moduleName(dependency: Dependency): String = {
    val module = dependency.applied.toCs.getModule
    s"${module.getOrganization}:${module.getName}"
  }
}
