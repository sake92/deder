package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class Outcome(moduleId: String, success: Boolean, fromCache: Boolean, error: Option[String] = None) derives JsonRW
