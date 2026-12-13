package ba.sake.deder.tooling

import scala.collection.immutable.VectorMap
import scala.util.control.NonFatal
import ba.sake.tupson.{*, given}

/** Minimal JSON-RPC 2.0 (https://www.jsonrpc.org/specification), one message per line. No batches. */
object JsonRpc {

  /** A request id: a string or an integer, echoed back unchanged. */
  type RequestId = Long | String

  /** `id` is None for a notification, which gets no response. */
  final case class Request(id: Option[RequestId], method: String, params: Json)

  final case class Error(code: Int, message: String, data: Option[Json] = None)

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
    val json =
      try line.parseJson[Json]
      catch { case NonFatal(e) => return Left((None, Error(Codes.ParseError, s"Parse error: ${e.getMessage}"))) }
    json match {
      case Json.Obj(fields) =>
        val parsedId: Either[String, Option[RequestId]] = fields.get("id") match {
          case None                => Right(None)
          case Some(Json.Str(s))   => Right(Some(s))
          case Some(Json.Num(raw)) => raw.toLongOption.map(Some(_)).toRight(s"id must be a string or an integer, got $raw")
          case Some(other)         => Left(s"id must be a string or an integer, got ${other.toJson()}")
        }
        val id = parsedId.getOrElse(None)
        def invalid(msg: String) = Left((id, Error(Codes.InvalidRequest, s"Invalid request: $msg")))
        if parsedId.isLeft then invalid(parsedId.left.toOption.get)
        else if !fields.get("jsonrpc").contains(Json.Str("2.0")) then invalid("""jsonrpc must be "2.0"""")
        else
          fields.get("method") match {
            case Some(Json.Str(method)) =>
              fields.get("params") match {
                case None                 => Right(Request(id, method, Json.Obj(VectorMap.empty)))
                case Some(p: Json.Obj)    => Right(Request(id, method, p))
                case Some(Json.Null)      => Right(Request(id, method, Json.Obj(VectorMap.empty)))
                case Some(_)              => invalid("params must be an object")
              }
            case _ => invalid("method must be a string")
          }
      case _: Json.Arr => Left((None, Error(Codes.InvalidRequest, "Invalid request: batches are not supported")))
      case _           => Left((None, Error(Codes.InvalidRequest, "Invalid request: not an object")))
    }
  }

  /** Decodes params; tupson ignores unknown fields and decodes missing Options as None. */
  def decodeParams[P: JsonRW](params: Json): Either[Error, P] =
    try Right(params.toJson().parseJson[P])
    catch { case NonFatal(e) => Left(Error(Codes.InvalidParams, s"Invalid params: ${e.getMessage}")) }

  private def idJson(id: Option[RequestId]): String = id match {
    case Some(n: Long)   => n.toString
    case Some(s: String) => (Json.Str(s): Json).toJson()
    case None            => "null"
  }

  def resultLine(id: RequestId, resultJson: String): String =
    s"""{"jsonrpc":"2.0","id":${idJson(Some(id))},"result":$resultJson}"""

  /** `id` is None when the request's id could not be read; it is sent as null. */
  def errorLine(id: Option[RequestId], error: Error): String = {
    val fields = VectorMap[String, Json]("code" -> Json.Num(error.code.toString), "message" -> Json.Str(error.message)) ++
      error.data.map("data" -> _)
    s"""{"jsonrpc":"2.0","id":${idJson(id)},"error":${(Json.Obj(fields): Json).toJson()}}"""
  }
}
