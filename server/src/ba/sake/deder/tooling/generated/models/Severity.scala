package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
enum Severity derives JsonRW {
  case ERROR, WARNING, INFO
  @fallback case Unknown
}
