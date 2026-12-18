package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class Cache(name: String, estimatedSize: Long, hits: Long, misses: Long, hitRate: Double, evictions: Long) derives JsonRW
