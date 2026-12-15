package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class TasksPlanParams(task: String, moduleIds: Seq[String] = Seq.empty) derives JsonRW
