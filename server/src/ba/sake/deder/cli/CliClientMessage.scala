package ba.sake.deder.cli

import ba.sake.tupson.JsonRW

import java.util.UUID

enum CliClientMessage derives JsonRW {
  case Help(args: Seq[String])
  case Version()
  case Modules(args: Seq[String])
  case Tasks(args: Seq[String])
  case Plan(args: Seq[String])
  case Exec(requestId: String, args: Seq[String], envVars: Map[String, String] = Map.empty)
  case Cancel(requestId: String)
  case Clean(args: Seq[String])
  case Import(args: Seq[String])
  case Complete(args: Seq[String])
  case Plugins(args: Seq[String])
  case Shutdown()
  case Tool(args: Seq[String])
  case Doctor(args: Seq[String], clientVersion: String = "unknown", clientChecksFailed: Boolean = false)

  def getRequestId: String = this match {
    case CliClientMessage.Exec(requestId, _, _) => requestId
    case CliClientMessage.Cancel(requestId)  => requestId
    case _                            => UUID.randomUUID.toString
  }
}
