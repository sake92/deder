package ba.sake.deder.tooling.protocol.clients
import ba.sake.ekser.RpcError
object Errors {
  val projectNotLoaded: RpcError = RpcError(-32000, "Project not loaded")
  val notFound: RpcError = RpcError(-32001, "Not found")
}
