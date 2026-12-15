package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class RequestsHistoryParams(limit: Option[Int] = None) derives JsonRW
