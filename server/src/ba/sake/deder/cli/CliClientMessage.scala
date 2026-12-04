package ba.sake.deder.cli

import ba.sake.tupson.JsonRW

import java.util.UUID

/** Every message carries the client's environment variables (`envVars`). The client adds `NO_COLOR` when its
  * stdout isn't a terminal. Older clients don't send them, older servers ignore them. */
enum CliClientMessage derives JsonRW {
  case Help(args: Seq[String], envVars: Map[String, String])
  case Version(envVars: Map[String, String])
  case Modules(args: Seq[String], envVars: Map[String, String])
  case Tasks(args: Seq[String], envVars: Map[String, String])
  case Plan(args: Seq[String], envVars: Map[String, String])
  case Exec(requestId: String, args: Seq[String], envVars: Map[String, String])
  case Cancel(requestId: String, envVars: Map[String, String])
  case Clean(args: Seq[String], envVars: Map[String, String])
  case Import(args: Seq[String], envVars: Map[String, String])
  case Complete(args: Seq[String], envVars: Map[String, String])
  case Plugins(args: Seq[String], envVars: Map[String, String])
  case Shutdown(envVars: Map[String, String])
  case Tool(args: Seq[String], envVars: Map[String, String])
  case Doctor(args: Seq[String], clientVersion: String = "unknown", clientChecksFailed: Boolean = false, envVars: Map[String, String])

  def envVars: Map[String, String]

  def getRequestId: String = this match {
    case CliClientMessage.Exec(requestId, _, _) => requestId
    case CliClientMessage.Cancel(requestId, _) => requestId
    case _                            => UUID.randomUUID.toString
  }
}
