package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class LockProgress(acquired: Int, total: Int, blockingOn: Option[String] = None, heldBy: Option[String] = None) derives JsonRW
