package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class Plan(stages: Seq[Seq[String]] = Seq.empty) derives JsonRW
