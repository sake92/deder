package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class Outcome(moduleId: String, success: Boolean, fromCache: Boolean, error: Option[String] = None, durationMillis: Option[Long] = None) derives JsonRW
