package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
enum RequestState derives JsonRW {
  case QUEUED, ACQUIRING_LOCKS, EXECUTING, COMPLETED

  /** A value added by a newer Deder server. */
  @fallback case UNKNOWN
}
