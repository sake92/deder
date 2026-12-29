package ba.sake.deder.publish

import ba.sake.deder.plugin.Hashable

import ba.sake.deder.core.hashStr
import ba.sake.tupson.JsonRW

case class PomSettings(
    groupId: String,
    artifactId: String,
    version: String
) derives JsonRW

object PomSettings {

  given Hashable[PomSettings] with {
    override def hash(value: PomSettings): String =
      Seq[String](value.groupId, value.artifactId, value.version).hashStr
  }
}
