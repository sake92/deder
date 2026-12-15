package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class DurationStats(min: Long, max: Long, mean: Long, p50: Long, p95: Long, p99: Long) derives JsonRW
