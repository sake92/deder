package ba.sake.deder.jvm

import ba.sake.deder.plugin.Hashable

import ba.sake.tupson.JsonRW
import ba.sake.deder.core.hashStr

case class ManifestEntries(
    mainAttributes: Map[String, String],
    groups: Map[String, Map[String, String]]
) derives JsonRW

object ManifestEntries {
  val Empty: ManifestEntries = ManifestEntries(Map.empty, Map.empty)

  given Hashable[ManifestEntries] with {
    override def hash(value: ManifestEntries): String =
      Seq(value.mainAttributes.hashStr, value.groups.hashStr).hashStr
  }
}
