package ba.sake.deder.tasks

import ba.sake.deder.deps.Dependency

object DependencyDedup {

  final case class DedupResult(
      deduplicated: Seq[Dependency],
      conflicts: Seq[DedupConflict]
  )

  final case class DedupConflict(
      coordinate: String,
      versions: Seq[String],
      keptVersion: String
  )

  /** Keeps the last declaration of each artifact. Artifacts of the same module with a different classifier, type or
    * extension (e.g. the main JAR and `classifier=natives-linux`) are different files, so they are all kept.
    */
  def deduplicate(deps: Seq[Dependency]): DedupResult =
    def key(dep: Dependency) =
      val applied = dep.applied
      (applied.module.organization, applied.module.name, dep.classifier, dep.artifactType, dep.artifactExtension)
    val grouped = deps.groupBy(key)
    // Iterate keys in first-seen order (groupBy values are non-deterministic)
    val keys = deps.map(key).distinct
    val deduped = Seq.newBuilder[Dependency]
    val conflictInfos = Seq.newBuilder[DedupConflict]
    keys.foreach { key =>
      val group = grouped(key)
      if group.size == 1 then deduped += group.head
      else
        val versions = group.map(_.applied.version)
        val kept = group.last
        val mod = kept.applied.module
        val coordinate = s"${mod.organization}:${mod.name}"
        deduped += kept
        if versions.distinct.size > 1 then
          conflictInfos += DedupConflict(
            coordinate = coordinate,
            versions = versions,
            keptVersion = kept.applied.version
          )
    }
    DedupResult(
      deduplicated = deduped.result(),
      conflicts = conflictInfos.result()
    )
}
