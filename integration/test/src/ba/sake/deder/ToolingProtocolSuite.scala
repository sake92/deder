package ba.sake.deder

import scala.collection.immutable.VectorMap
import ba.sake.tupson.{*, given}

/** Drives the Deder Tooling Protocol through `deder api`, like a script or agent would. */
class ToolingProtocolSuite extends BaseIntegrationSuite {

  private val multiProjectPath = os.RelPath("sample-projects/multi")

  /** Sends the requests through `deder api`, returns the responses by id. */
  private def api(projectPath: os.Path, requests: String*): Map[String, VectorMap[String, Json]] = {
    val res = os
      .proc("java", "-jar", dederClientPath, "api")
      .call(cwd = projectPath, stdin = requests.mkString("", "\n", "\n"), stderr = os.Pipe, check = false)
    assertEquals(res.exitCode, 0, res.err.text())
    res.out.lines().filter(_.nonEmpty).map(_.parseJson[Json]).collect { case Json.Obj(fields) =>
      val id = fields.get("id") match {
        case Some(Json.Num(n)) => n
        case Some(Json.Str(s)) => s
        case _                 => "null"
      }
      id -> fields
    }.toMap
  }

  private def request(id: Int, method: String, params: String = "{}"): String =
    s"""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""

  private def result(resp: VectorMap[String, Json]): Json =
    resp.getOrElse("result", fail(s"expected a result, got: ${(Json.Obj(resp): Json).toJson()}"))

  private def field(json: Json, name: String): Json = json match {
    case Json.Obj(fields) => fields.getOrElse(name, Json.Null)
    case _                => Json.Null
  }

  private def str(json: Json): String = json match {
    case Json.Str(s) => s
    case other       => other.toJson()
  }

  private def arr(json: Json): Vector[Json] = json match {
    case Json.Arr(values) => values
    case _                => Vector.empty
  }

  test("server info, modules, tasks and errors") {
    withTestProject(multiProjectPath) { projectPath =>
      val responses = api(
        projectPath,
        request(1, "server/info"),
        request(2, "modules/list"),
        request(3, "tasks/list", """{"moduleId":"common"}"""),
        request(4, "no/such/method"),
        request(5, "requests/get", """{"requestId":"nope"}""")
      )
      val info = result(responses("1"))
      assertEquals(str(field(info, "protocolVersion")), "1.0")
      assertEquals(field(info, "projectLoaded"), Json.Bool(true))
      assert(str(field(field(info, "jvm"), "javaVersion")).nonEmpty)

      val moduleIds = arr(result(responses("2"))).map(m => str(field(m, "id")))
      assert(moduleIds.contains("common"), moduleIds)
      assert(arr(result(responses("3"))).map(t => str(field(t, "name"))).contains("compile"))

      assertEquals(field(responses("4")("error"), "code"), Json.Num("-32601"))
      assertEquals(field(responses("5")("error"), "code"), Json.Num("-32001"))
    }
  }

  test("a CLI request is visible with its output, outcomes and summary") {
    withTestProject(multiProjectPath) { projectPath =>
      val exec = executeDederCommand(projectPath, "exec", "-t", "compile", "-m", "common")
      assertEquals(exec.exitCode, 0, exec.err.text())

      val history = arr(result(api(projectPath, request(1, "requests/history"))("1")))
      val cliRequest = history
        .find(r => str(field(r, "caller")) == "cli" && str(field(r, "task")) == "compile")
        .getOrElse(fail(s"no CLI compile request in history: $history"))
      val requestId = str(field(cliRequest, "requestId"))
      val finished = field(cliRequest, "finished")
      assertEquals(field(finished, "success"), Json.Bool(true))
      assertEquals(arr(field(finished, "outcomes")).map(o => str(field(o, "moduleId"))), Vector("common"))
      assert(str(field(finished, "summary")).contains("common"), finished.toJson())

      val output = result(api(projectPath, request(2, "requests/output", s"""{"requestId":"$requestId"}"""))("2"))
      assertEquals(field(output, "finished"), Json.Bool(true))
      val kinds = arr(field(output, "entries")).map(e => str(field(e, "kind"))).toSet
      assert(kinds.contains("CompileFinished"), kinds)
      assert(kinds.contains("RequestFinished"), kinds)
    }
  }

  test("tasks/run starts a request that can be followed to the end") {
    withTestProject(multiProjectPath) { projectPath =>
      val run = result(api(projectPath, request(1, "tasks/run", """{"task":"compile","moduleIds":["common"]}"""))("1"))
      val requestId = str(field(run, "requestId"))

      val deadline = System.currentTimeMillis() + 120_000
      var finished: Json = Json.Null
      while finished == Json.Null && System.currentTimeMillis() < deadline do {
        val req = result(api(projectPath, request(2, "requests/get", s"""{"requestId":"$requestId"}"""))("2"))
        assertEquals(str(field(req, "caller")), "tooling")
        finished = field(req, "finished")
        if finished == Json.Null then Thread.sleep(500)
      }
      assertEquals(field(finished, "success"), Json.Bool(true), finished.toJson())

      val output = result(api(projectPath, request(3, "requests/output", s"""{"requestId":"$requestId"}"""))("3"))
      assertEquals(field(output, "finished"), Json.Bool(true))
      assert(arr(field(output, "entries")).nonEmpty)
    }
  }

  test("an invalid task is rejected without starting a request") {
    withTestProject(multiProjectPath) { projectPath =>
      val resp = api(projectPath, request(1, "tasks/run", """{"task":"nonExistentTask"}"""))("1")
      assertEquals(field(resp("error"), "code"), Json.Num("-32602"))
      assert(arr(result(api(projectPath, request(2, "requests/list"))("2"))).isEmpty)
    }
  }
}
