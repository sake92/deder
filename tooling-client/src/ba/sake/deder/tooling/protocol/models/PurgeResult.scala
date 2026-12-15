package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class PurgeResult(cachesCleared: Int, historyEntriesRemoved: Int) derives JsonRW
