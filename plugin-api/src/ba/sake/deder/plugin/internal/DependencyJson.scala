package ba.sake.deder.plugin.internal

import ba.sake.tupson.JsonRW

/** Internal: may change in any release, do not use it in plugins. */
final case class DependencyJson(declaration: String, scalaVersion: String, platform: Option[String] = None)
    derives JsonRW
