package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}
import ba.sake.deder.tooling.JsonRpc.{Codes, Reply}

class JsonRpcSuite extends munit.FunSuite {

  private def parse(line: String) = JsonRpc.parseRequest(line)
  private def code(line: String): Int = parse(line).left.toOption.get._2.code

  test("parses a request into its typed call") {
    val req = parse("""{"jsonrpc":"2.0","id":1,"method":"tasks/run","params":{"task":"compile","extra":true}}""")
    assertEquals(req, Right(JsonRpc.Request(Some(1L), ToolingCall.`tasks/run`(TasksRunParams("compile", None, None)))))
  }

  test("params may be left out when the method takes none, or all its params are optional") {
    assertEquals(parse("""{"jsonrpc":"2.0","id":1,"method":"server/info"}""").map(_.call), Right(ToolingCall.`server/info`))
    assertEquals(
      parse("""{"jsonrpc":"2.0","id":1,"method":"server/info","params":{}}""").map(_.call),
      Right(ToolingCall.`server/info`)
    )
    assertEquals(
      parse("""{"jsonrpc":"2.0","id":1,"method":"tasks/list"}""").map(_.call),
      Right(ToolingCall.`tasks/list`(TasksListParams(None)))
    )
  }

  test("a request without id is a notification") {
    assertEquals(parse("""{"jsonrpc":"2.0","method":"caches/purge"}""").map(_.id), Right(None))
  }

  test("invalid input gets the standard error codes") {
    assertEquals(code("not json"), Codes.ParseError)
    assertEquals(code("""{"id":1,"method":"server/info"}"""), Codes.InvalidRequest)
    assertEquals(code("""{"jsonrpc":"1.0","id":1,"method":"server/info"}"""), Codes.InvalidRequest)
    assertEquals(code("""{"jsonrpc":"2.0","id":1}"""), Codes.InvalidRequest)
    assertEquals(code("""[{"jsonrpc":"2.0","id":1,"method":"server/info"}]"""), Codes.InvalidRequest)
    assertEquals(code("""{"jsonrpc":"2.0","id":1,"method":"nope/x"}"""), Codes.MethodNotFound)
    assertEquals(code("""{"jsonrpc":"2.0","id":1,"method":"tasks/run"}"""), Codes.InvalidParams)
    assertEquals(code("""{"jsonrpc":"2.0","id":1,"method":"tasks/run","params":{"task":1}}"""), Codes.InvalidParams)
    assertEquals(code("""{"jsonrpc":"2.0","id":1,"method":"tasks/list","params":[1]}"""), Codes.InvalidParams)
  }

  test("invalid params say which field is wrong, and keep the request id") {
    val (id, error) = parse("""{"jsonrpc":"2.0","id":"a","method":"tasks/run","params":{"task":1}}""").left.toOption.get
    assertEquals(id, Some("a"))
    assert(error.message.contains("$.params.task"), error.message)
  }

  test("the id of an invalid request is echoed in the error") {
    val (id, _) = parse("""{"id":"abc","method":"x"}""").left.toOption.get
    assertEquals(id, Some("abc"))
  }

  test("ids are strings or integers, echoed back as sent") {
    assertEquals(Reply(1).line("a-1"), """{"jsonrpc":"2.0","id":"a-1","result":1}""")
    val bigId = parse("""{"jsonrpc":"2.0","id":17000000000123,"method":"server/info"}""").toOption.get.id.get
    assertEquals(Reply(1).line(bigId), """{"jsonrpc":"2.0","id":17000000000123,"result":1}""")
  }

  test("other ids are invalid requests, answered with a null id") {
    for badId <- Seq("1.5", "true", "{}", "[1]") do
      val (id, err) = parse(s"""{"jsonrpc":"2.0","id":$badId,"method":"server/info"}""").left.toOption.get
      assertEquals(id, None, badId)
      assertEquals(err.code, Codes.InvalidRequest, badId)
  }

  test("responses are single-line JSON-RPC objects") {
    assertEquals(Reply(Map("a" -> 1)).line(3L), """{"jsonrpc":"2.0","id":3,"result":{"a":1}}""")
    assertEquals(
      JsonRpc.errorLine(None, JsonRpc.notFound("request", "Request not found: x")),
      """{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Request not found: x","data":{"kind":"request"}}}"""
    )
  }
}
