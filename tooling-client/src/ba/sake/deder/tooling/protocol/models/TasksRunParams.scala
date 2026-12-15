package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class TasksRunParams(task: String, moduleIds: Seq[String] = Seq.empty, args: Seq[String] = Seq.empty) derives JsonRW
