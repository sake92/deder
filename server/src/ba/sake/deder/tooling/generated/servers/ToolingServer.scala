package ba.sake.deder.tooling.generated.servers
import java.time.*
import java.util.UUID
import ba.sake.tupson.{ given, * }
import ba.sake.ekser.*
import ba.sake.deder.tooling.generated.models.*
import ba.sake.deder.tooling.ToolingHandlers
class ToolingServer(handlers: ToolingHandlers) {
  def routes = RpcRoutes {
    case "server/info" =>
      RpcResult(handlers.serverInfo())
    case "modules/list" =>
      RpcResult(handlers.modules())
    case "tasks/list" =>
      case class Params(moduleId: Option[String] = None) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.tasks(params.moduleId))
    case "tasks/plan" =>
      case class Params(task: String, moduleIds: Seq[String] = Seq.empty) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.plan(params.task, params.moduleIds))
    case "tasks/run" =>
      case class Params(task: String, moduleIds: Seq[String] = Seq.empty, args: Seq[String] = Seq.empty) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.run(params.task, params.moduleIds, params.args))
    case "requests/list" =>
      RpcResult(handlers.requests())
    case "requests/get" =>
      case class Params(requestId: String) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.request(params.requestId))
    case "requests/history" =>
      case class Params(limit: Option[Int] = None) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.history(params.limit))
    case "requests/output" =>
      case class Params(requestId: String, from: Option[Long] = None) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.output(params.requestId, params.from))
    case "requests/cancel" =>
      case class Params(requestId: String) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      RpcResult(handlers.cancel(params.requestId))
    case "stats/tasks" =>
      RpcResult(handlers.taskStats())
    case "caches/list" =>
      RpcResult(handlers.caches())
    case "caches/purge" =>
      RpcResult(handlers.purgeCaches())
    case "plugins/list" =>
      RpcResult(handlers.plugins())
  }
}
