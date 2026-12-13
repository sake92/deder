package ba.sake.deder.tooling

import scala.collection.immutable.VectorMap
import scala.util.control.NonFatal
import ba.sake.tupson.{*, given}

/** Minimal JSON-RPC 2.0 (https://www.jsonrpc.org/specification), one message per line. No batches. */
object JsonRpc {

  final case class Request(id: Option[Json], method: String, params: Json)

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
  def parseRequest(line: String): Either[(Json, Error), Request] = {
    val json =
      try line.parseJson[Json]
      catch { case NonFatal(e) => return Left((Json.Null, Error(Codes.ParseError, s"Parse error: ${e.getMessage}"))) }
    json match {
      case Json.Obj(fields) =>
        val id = fields.get("id")
        val idOrNull = id.getOrElse(Json.Null)
        def invalid(msg: String) = Left((idOrNull, Error(Codes.InvalidRequest, s"Invalid request: $msg")))
        if !fields.get("jsonrpc").contains(Json.Str("2.0")) then invalid("""jsonrpc must be "2.0"""")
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
      case _: Json.Arr => Left((Json.Null, Error(Codes.InvalidRequest, "Invalid request: batches are not supported")))
      case _           => Left((Json.Null, Error(Codes.InvalidRequest, "Invalid request: not an object")))
    }
  }

  /** Decodes params; tupson ignores unknown fields and decodes missing Options as None. */
  def decodeParams[P: JsonRW](params: Json): Either[Error, P] =
    try Right(params.toJson().parseJson[P])
    catch { case NonFatal(e) => Left(Error(Codes.InvalidParams, s"Invalid params: ${e.getMessage}")) }

  def resultLine(id: Json, resultJson: String): String =
    s"""{"jsonrpc":"2.0","id":${id.toJson()},"result":$resultJson}"""

  def errorLine(id: Json, error: Error): String = {
    val fields = VectorMap[String, Json]("code" -> Json.Num(error.code.toString), "message" -> Json.Str(error.message)) ++
      error.data.map("data" -> _)
    s"""{"jsonrpc":"2.0","id":${id.toJson()},"error":${(Json.Obj(fields): Json).toJson()}}"""
  }
}
