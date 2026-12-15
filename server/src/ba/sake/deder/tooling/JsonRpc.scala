package ba.sake.deder.tooling

import scala.collection.immutable.VectorMap
import scala.util.control.NonFatal
import ba.sake.tupson.{*, given}

/** Minimal JSON-RPC 2.0 (https://www.jsonrpc.org/specification), one message per line. No batches. */
object JsonRpc {

  /** A request id: a string or an integer, echoed back unchanged. */
  type RequestId = Long | String

  /** The envelope of a request. The method and its params are read separately, as a [[ToolingCall]]. */
  final case class Envelope(jsonrpc: "2.0", id: Option[RequestId]) derives JsonRW

  /** Only the id, to echo it back when the rest of the envelope is invalid. */
  private final case class IdOnly(id: Option[RequestId]) derives JsonRW

  final case class Error(code: Int, message: String, data: Option[Json] = None) derives JsonRW

  final case class Response[R](jsonrpc: "2.0", id: RequestId, result: R) derives JsonRW

  /** `id` is None (null) when the request's id could not be read. */
  final case class ErrorResponse(jsonrpc: "2.0", id: Option[RequestId], error: Error) derives JsonRW

  /** `id` is None for a notification, which gets no response. */
  final case class Request(id: Option[RequestId], call: ToolingCall)

  /** A method's result, ready to be written as the response to any request id. */
  final class Reply private (write: RequestId => String) {
    def line(id: RequestId): String = write(id)
  }

  object Reply {
    def apply[R: JsonRW](result: R): Reply = new Reply(id => Response("2.0", id, result).toJson())
  }

  object Codes {
    val ParseError = -32700
    val InvalidRequest = -32600
    val MethodNotFound = -32601
    val InvalidParams = -32602
    val InternalError = -32603
    val ProjectNotLoaded = -32000
    val NotFound = -32001
  }

  def notFound(kind: String, message: String): Error =
    Error(Codes.NotFound, message, Some(Json.Obj(VectorMap("kind" -> Json.Str(kind)))))

  def projectNotLoaded(configError: String): Error =
    Error(
      Codes.ProjectNotLoaded,
      s"Project not loaded: $configError",
      Some(Json.Obj(VectorMap("configError" -> Json.Str(configError))))
    )

  /** Parses one line into a request, or the error response to send back (with its id, if one could be read). */
  def parseRequest(line: String): Either[(Option[RequestId], Error), Request] = {
    def failure(id: Option[RequestId], code: Int, message: String) = Left((id, Error(code, message)))
    val json =
      try line.parseJson[Json]
      catch { case NonFatal(e) => return failure(None, Codes.ParseError, s"Parse error: ${e.getMessage}") }
    json match {
      case Json.Obj(fields) =>
        val readableId =
          try line.parseJson[IdOnly].id
          catch { case NonFatal(_) => None }
        val envelope =
          try Right(line.parseJson[Envelope])
          catch { case NonFatal(e) => Left(e.getMessage) }
        envelope match {
          case Left(message) => failure(readableId, Codes.InvalidRequest, s"Invalid request: $message")
          case Right(env) =>
            fields.get("method") match {
              case Some(Json.Str(_)) =>
                try {
                  line.parseJson[ToolingCall] match {
                    case ToolingCall.Unknown(method) => failure(env.id, Codes.MethodNotFound, s"Method not found: $method")
                    case call                        => Right(Request(env.id, call))
                  }
                } catch { case NonFatal(e) => failure(env.id, Codes.InvalidParams, s"Invalid params: ${e.getMessage}") }
              case _ => failure(env.id, Codes.InvalidRequest, "Invalid request: method must be a string")
            }
        }
      case _: Json.Arr => failure(None, Codes.InvalidRequest, "Invalid request: batches are not supported")
      case _           => failure(None, Codes.InvalidRequest, "Invalid request: not an object")
    }
  }

  def errorLine(id: Option[RequestId], error: Error): String =
    ErrorResponse("2.0", id, error).toJson()
}
