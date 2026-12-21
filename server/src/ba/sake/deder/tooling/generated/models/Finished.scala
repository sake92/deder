package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class Finished(durationMillis: Long, success: Boolean, error: Option[String] = None, outcomes: Seq[Outcome] = Seq.empty, summary: Option[String] = None, cancelled: Option[Boolean] = None) derives JsonRW
