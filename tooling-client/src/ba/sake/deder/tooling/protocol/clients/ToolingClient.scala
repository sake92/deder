package ba.sake.deder.tooling.protocol.clients
import java.time.*
import java.util.UUID
import ba.sake.tupson.{ given, * }
import ba.sake.ekser.*
import ba.sake.deder.tooling.protocol.models.*
class ToolingClient(rpc: RpcClient) {
  def serverInfo(): ServerInfo = {
    RpcResult.decode[ServerInfo](rpc.request("server/info", None))
  }
  def modulesList(): Seq[Module] = {
    RpcResult.decode[Seq[Module]](rpc.request("modules/list", None))
  }
  def tasksList(moduleId: Option[String] = None): Seq[Task] = {
    RpcResult.decode[Seq[Task]](rpc.request("tasks/list", RpcParams.byName("moduleId" -> moduleId.flatMap(RpcParams.encode))))
  }
  def tasksPlan(task: String, moduleIds: Seq[String] = Seq.empty): Plan = {
    RpcResult.decode[Plan](rpc.request("tasks/plan", RpcParams.byName("task" -> RpcParams.encode(task), "moduleIds" -> RpcParams.encode(moduleIds))))
  }
  def tasksRun(task: String, moduleIds: Seq[String] = Seq.empty, args: Seq[String] = Seq.empty): RunResult = {
    RpcResult.decode[RunResult](rpc.request("tasks/run", RpcParams.byName("task" -> RpcParams.encode(task), "moduleIds" -> RpcParams.encode(moduleIds), "args" -> RpcParams.encode(args))))
  }
  def requestsList(): Seq[Request] = {
    RpcResult.decode[Seq[Request]](rpc.request("requests/list", None))
  }
  def requestsGet(requestId: String): Request = {
    RpcResult.decode[Request](rpc.request("requests/get", RpcParams.byName("requestId" -> RpcParams.encode(requestId))))
  }
  def requestsHistory(limit: Option[Int] = None): Seq[Request] = {
    RpcResult.decode[Seq[Request]](rpc.request("requests/history", RpcParams.byName("limit" -> limit.flatMap(RpcParams.encode))))
  }
  def requestsOutput(requestId: String, from: Option[Long] = None): OutputPage = {
    RpcResult.decode[OutputPage](rpc.request("requests/output", RpcParams.byName("requestId" -> RpcParams.encode(requestId), "from" -> from.flatMap(RpcParams.encode))))
  }
  def requestsCancel(requestId: String): CancelResult = {
    RpcResult.decode[CancelResult](rpc.request("requests/cancel", RpcParams.byName("requestId" -> RpcParams.encode(requestId))))
  }
  def statsTasks(): Seq[TaskStats] = {
    RpcResult.decode[Seq[TaskStats]](rpc.request("stats/tasks", None))
  }
  def cachesList(): Seq[Cache] = {
    RpcResult.decode[Seq[Cache]](rpc.request("caches/list", None))
  }
  def cachesPurge(): PurgeResult = {
    RpcResult.decode[PurgeResult](rpc.request("caches/purge", None))
  }
  def pluginsList(): Seq[Plugin] = {
    RpcResult.decode[Seq[Plugin]](rpc.request("plugins/list", None))
  }
}
