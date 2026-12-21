package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
enum LogLevel derives JsonRW {
  case ERROR, WARNING, INFO, DEBUG, TRACE
  @fallback case Unknown
}
