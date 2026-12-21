package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
enum RequestState derives JsonRW {
  case QUEUED, ACQUIRING_LOCKS, EXECUTING, COMPLETED
  @fallback case Unknown
}
