package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class RequestsOutputParams(requestId: String, from: Option[Long] = None) derives JsonRW
