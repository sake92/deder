package ba.sake.deder.deps

trait DependencyResolverApi {

  /** @param replacedLibraries
    *   `org:name` of libraries to leave out, also when another library needs them, see [[ModuleLibrary]]. A build can have
    *   hundreds, so they are given once for the whole resolution instead of being excluded from each dependency.
    */
  def fetchFiles(
      dependencies: Seq[Dependency],
      notifications: Option[ba.sake.deder.core.ServerNotificationsLogger] = None,
      replacedLibraries: Seq[String] = Seq.empty
  ): Seq[os.Path]

  def fetchFile(dependency: Dependency): os.Path

  /** Fetches source JARs for all given dependencies in parallel. Each dependency is fetched independently so a single
    * failed or slow source lookup does not prevent others from completing. Per-dependency timeout is 30 seconds.
    */
  def fetchSourceFiles(
      dependencies: Seq[Dependency],
      notifications: Option[ba.sake.deder.core.ServerNotificationsLogger] = None,
      replacedLibraries: Seq[String] = Seq.empty
  ): Seq[os.Path]

  /** Resolves the transitive dependency graph and returns coordinates as (org, name, version) triples. */
  def resolveTransitiveCoordinates(
      dependencies: Seq[Dependency],
      notifications: Option[ba.sake.deder.core.ServerNotificationsLogger] = None,
      replacedLibraries: Seq[String] = Seq.empty
  ): Seq[(String, String, String)]

  /** The versions that the BOMs of the given version-less dependencies have for them, by `org:name`. Dependencies that
    * no BOM has are left out.
    */
  def managedVersions(
      dependencies: Seq[Dependency],
      notifications: Option[ba.sake.deder.core.ServerNotificationsLogger] = None
  ): Map[String, String]

  /** All versions of `org:name` in the configured repositories. Throws if no repository lists any. */
  def availableVersions(org: String, name: String): Seq[String]

  def buildDepTree(
      dependencies: Seq[Dependency],
      notifications: Option[ba.sake.deder.core.ServerNotificationsLogger] = None,
      replacedLibraries: Seq[String] = Seq.empty
  ): DepTree
}
