package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class TaskStats(task: String, executions: Long, cacheHits: Long, errors: Long, durationMillis: DurationStats, lastError: Option[String] = None) derives JsonRW
