package ba.sake.deder.tooling

import scala.collection.immutable.VectorMap
import scala.util.control.NonFatal
import ba.sake.tupson.{*, given}
import ba.sake.ekser.{RpcError, RpcException}

/** Deder's part of JSON-RPC 2.0: its error codes, and decoding a call into a typed [[ToolingCall]]. The envelope,
  * framing, ids and the standard errors are Ekser's (https://github.com/sake92/ekser).
  */
object JsonRpc {

  object Codes {
    val ProjectNotLoaded = -32000
    val NotFound = -32001
  }

  def notFound(kind: String, message: String): RpcError =
    RpcError(Codes.NotFound, message, Some(Json.Obj(VectorMap("kind" -> Json.Str(kind)))))

  def projectNotLoaded(configError: String): RpcError =
    RpcError(
      Codes.ProjectNotLoaded,
      s"Project not loaded: $configError",
      Some(Json.Obj(VectorMap("configError" -> Json.Str(configError))))
    )

  /** Decodes a method and its params into a call. Throws [[RpcException]]: -32601 for an unknown method, -32602 for
    * params that don't fit it.
    */
  def decodeCall(method: String, params: Option[Json]): ToolingCall = {
    val fields = VectorMap("method" -> Json.Str(method)) ++ params.filterNot(_ == Json.Null).map("params" -> _)
    val call =
      try (Json.Obj(fields): Json).toJson().parseJson[ToolingCall]
      catch { case NonFatal(e) => throw RpcException(RpcError.invalidParams(e.getMessage)) }
    call match {
      case ToolingCall.Unknown(_) => throw RpcException(RpcError.methodNotFound(method))
      case known                  => known
    }
  }
}
