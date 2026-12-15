package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
case class OutputPage(next: Long, finished: Boolean, truncated: Boolean, entries: Seq[OutputEntry] = Seq.empty) derives JsonRW
