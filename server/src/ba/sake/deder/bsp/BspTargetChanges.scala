package ba.sake.deder.bsp

import ch.epfl.scala.bsp4j.{BuildTargetEvent, BuildTargetEventKind, BuildTargetIdentifier}
import ba.sake.deder.config.DederProject.DederModule

private[deder] object BspTargetChanges {

  /** Build target events for a project config reload: diffs the BSP-visible modules before and after by id.
    *   - added modules → CREATED, removed → DELETED, modules whose config changed → CHANGED
    *   - no previous visible modules (first load, or previous config failed to load) → CHANGED for every module
    *   - nothing changed → no events
    *
    * Events are sorted by kind (CREATED, DELETED, CHANGED), then by module id.
    */
  def events(oldModules: Seq[DederModule], newModules: Seq[DederModule], rootUri: String): Seq[BuildTargetEvent] = {
    val oldById = visibleById(oldModules)
    val newById = visibleById(newModules)

    def make(kind: BuildTargetEventKind)(ids: Iterable[String]): Seq[BuildTargetEvent] =
      ids.toSeq.sorted.map { id =>
        val event = new BuildTargetEvent(new BuildTargetIdentifier(s"$rootUri#$id"))
        event.setKind(kind)
        event
      }

    if oldById.isEmpty then make(BuildTargetEventKind.CHANGED)(newById.keys)
    else {
      val commonIds = oldById.keySet.intersect(newById.keySet)
      make(BuildTargetEventKind.CREATED)(newById.keySet -- oldById.keySet) ++
        make(BuildTargetEventKind.DELETED)(oldById.keySet -- newById.keySet) ++
        make(BuildTargetEventKind.CHANGED)(commonIds.filter(id => oldById(id) != newById(id)))
    }
  }

  private def visibleById(modules: Seq[DederModule]): Map[String, DederModule] = {
    val visibleIds = BspVisibleTargets.visibleModuleIds(modules)
    modules.filter(m => visibleIds.contains(m.id)).map(m => m.id -> m).toMap
  }
}
