package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}
import ba.sake.ekser.{RpcError, RpcException}

class JsonRpcSuite extends munit.FunSuite {

  private def decode(method: String, params: String | Null = null) =
    JsonRpc.decodeCall(method, Option(params).map(_.parseJson[Json]))

  private def errorOf(method: String, params: String | Null = null): RpcError =
    intercept[RpcException](decode(method, params)).error

  test("decodes a method and its params into a typed call, ignoring unknown fields") {
    assertEquals(decode("tasks/run", """{"task":"compile","extra":true}"""), ToolingCall.`tasks/run`(TasksRunParams("compile")))
  }

  test("params may be left out when the method takes none, or all its params are optional") {
    assertEquals(decode("server/info"), ToolingCall.`server/info`)
    assertEquals(decode("server/info", "{}"), ToolingCall.`server/info`)
    assertEquals(decode("server/info", "null"), ToolingCall.`server/info`)
    assertEquals(decode("tasks/list"), ToolingCall.`tasks/list`(TasksListParams(None)))
  }

  test("an unknown method is -32601") {
    assertEquals(errorOf("nope/x").code, RpcError.MethodNotFoundCode)
  }

  test("params that don't fit the method are -32602, saying which field is wrong") {
    assertEquals(errorOf("tasks/run").code, RpcError.InvalidParamsCode)
    assertEquals(errorOf("tasks/list", "[1]").code, RpcError.InvalidParamsCode)
    val error = errorOf("tasks/run", """{"task":1}""")
    assertEquals(error.code, RpcError.InvalidParamsCode)
    assert(error.message.contains("$.params.task"), error.message)
  }
}
