package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class TasksListParams(moduleId: Option[String] = None) derives JsonRW
