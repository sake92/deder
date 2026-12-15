package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class Plugin(id: String, loaded: Boolean, error: Option[String] = None, tasks: Seq[String] = Seq.empty) derives JsonRW
