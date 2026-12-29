package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}
import ba.sake.ekser.{RpcContext, RpcError, RpcException, RpcHandler}
import ba.sake.deder.tooling.generated.servers.ToolingServer

/** Method and params decoding of the generated routes. The params are decoded before the handlers are called, so
  * these tests need none: a call that gets past decoding fails on the missing handlers, with -32603.
  */
class ToolingRoutesSuite extends munit.FunSuite {

  private val handler = ToolingSocketServer.handler(ToolingServer(null).routes, ba.sake.deder.core.ProjectContext(os.temp.dir()))

  private def errorOf(method: String, params: String | Null = null): RpcError =
    intercept[RpcException](handler.handle(RpcContext(method, Option(params).map(_.parseJson[Json])))).error

  test("an unknown method is -32601") {
    assertEquals(errorOf("nope/x").code, RpcError.MethodNotFoundCode)
  }

  test("params that don't fit the method are -32602, saying which field is wrong") {
    assertEquals(errorOf("tasks/run").code, RpcError.InvalidParamsCode)
    assertEquals(errorOf("tasks/run", "{}").code, RpcError.InvalidParamsCode)
    val error = errorOf("tasks/run", """{"task":1}""")
    assertEquals(error.code, RpcError.InvalidParamsCode)
    assert(error.message.contains("task"), error.message)
  }

  test("optional params may be left out") {
    assertEquals(errorOf("tasks/run", """{"task":"compile"}""").code, RpcError.InternalErrorCode)
    assertEquals(errorOf("tasks/list").code, RpcError.InternalErrorCode)
    assertEquals(errorOf("requests/history", "null").code, RpcError.InternalErrorCode)
  }

  test("unknown params are ignored, so newer clients work with older servers") {
    assertEquals(errorOf("tasks/run", """{"task":"compile","extra":true}""").code, RpcError.InternalErrorCode)
  }
}
