package ba.sake.deder.tooling

import scala.collection.immutable.VectorMap
import ba.sake.tupson.Json
import ba.sake.ekser.RpcError
import ba.sake.deder.tooling.generated.servers.Errors

/** Deder's JSON-RPC errors, with their `data`. The codes are in tooling-protocol/openrpc.json (generated [[Errors]]);
  * the envelope, framing, ids and the standard errors are Ekser's (https://github.com/sake92/ekser).
  */
object JsonRpc {

  def notFound(kind: String, message: String): RpcError =
    RpcError(Errors.notFound.code, message, Some(Json.Obj(VectorMap("kind" -> Json.Str(kind)))))

  def projectNotLoaded(configError: String): RpcError =
    RpcError(
      Errors.projectNotLoaded.code,
      s"Project not loaded: $configError",
      Some(Json.Obj(VectorMap("configError" -> Json.Str(configError))))
    )
}
