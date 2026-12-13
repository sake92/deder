package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}

class JsonRpcSuite extends munit.FunSuite {

  test("parses a request, params default to an empty object") {
    val req = JsonRpc.parseRequest("""{"jsonrpc":"2.0","id":1,"method":"server/info"}""").toOption.get
    assertEquals(req.method, "server/info")
    assertEquals(req.id, Some(Json.Num("1")))
    assertEquals(req.params.toJson(), "{}")
  }

  test("a request without id is a notification") {
    val req = JsonRpc.parseRequest("""{"jsonrpc":"2.0","method":"caches/purge"}""").toOption.get
    assertEquals(req.id, None)
  }

  test("invalid input gets the standard error codes") {
    def code(line: String) = JsonRpc.parseRequest(line).left.toOption.get._2.code
    assertEquals(code("not json"), JsonRpc.Codes.ParseError)
    assertEquals(code("""{"id":1,"method":"x"}"""), JsonRpc.Codes.InvalidRequest)
    assertEquals(code("""{"jsonrpc":"2.0","id":1}"""), JsonRpc.Codes.InvalidRequest)
    assertEquals(code("""{"jsonrpc":"2.0","id":1,"method":"x","params":[1]}"""), JsonRpc.Codes.InvalidRequest)
    assertEquals(code("""[{"jsonrpc":"2.0","id":1,"method":"x"}]"""), JsonRpc.Codes.InvalidRequest)
  }

  test("the id of an invalid request is echoed in the error") {
    val (id, _) = JsonRpc.parseRequest("""{"id":"abc","method":"x"}""").left.toOption.get
    assertEquals(id, Json.Str("abc"))
  }

  test("params ignore unknown fields and decode missing options as None") {
    val params = """{"requestId":"r1","extra":true}""".parseJson[Json]
    assertEquals(JsonRpc.decodeParams[RequestsOutputParams](params), Right(RequestsOutputParams("r1", None)))
    assertEquals(
      JsonRpc.decodeParams[RequestsOutputParams]("{}".parseJson[Json]).left.toOption.map(_.code),
      Some(JsonRpc.Codes.InvalidParams)
    )
  }

  test("responses are single-line JSON-RPC objects") {
    assertEquals(JsonRpc.resultLine(Json.Num("3"), """{"a":1}"""), """{"jsonrpc":"2.0","id":3,"result":{"a":1}}""")
    val err = JsonRpc.errorLine(Json.Null, JsonRpc.notFound("request", "Request not found: x"))
    assertEquals(
      err,
      """{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Request not found: x","data":{"kind":"request"}}}"""
    )
  }
}
