package ba.sake.deder.tooling.protocol.models
import ba.sake.tupson.*
enum LogLevel derives JsonRW {
  case ERROR, WARNING, INFO, DEBUG, TRACE

  /** A value added by a newer Deder server. */
  @fallback case UNKNOWN
}
