package ba.sake.deder.cli

import java.util.UUID
import ba.sake.tupson.*

class CliClientMessageSuite extends munit.FunSuite {

  test("CliClientMessage.Exec should preserve client-owned requestId") {
    val requestId = "request-123"
    val message = CliClientMessage.Exec(requestId, Seq("exec", "-m", "server"), Map.empty)

    assertEquals(message.getRequestId, requestId)
  }

  test("CliClientMessage.Cancel should preserve client-owned requestId") {
    val requestId = "request-123"
    val message = CliClientMessage.Cancel(requestId, Map.empty)

    assertEquals(message.getRequestId, requestId)
  }

  test("Non-request CliClientMessage types should produce UUID-shaped requestId") {
    val messages = Seq[CliClientMessage](
      CliClientMessage.Help(Seq.empty, Map.empty),
      CliClientMessage.Version(Map.empty),
      CliClientMessage.Modules(Seq.empty, Map.empty),
      CliClientMessage.Tasks(Seq.empty, Map.empty),
      CliClientMessage.Plan(Seq.empty, Map.empty),
      CliClientMessage.Clean(Seq.empty, Map.empty),
      CliClientMessage.Import(Seq.empty, Map.empty),
      CliClientMessage.Complete(Seq.empty, Map.empty),
      CliClientMessage.Plugins(Seq.empty, Map.empty),
      CliClientMessage.Shutdown(Map.empty),
      CliClientMessage.Tool(Seq.empty, Map.empty)
    )

    messages.foreach { message =>
      val requestId = message.getRequestId
      assertNoDiff(UUID.fromString(requestId).toString, requestId)
    }
  }

  test("messages from older clients, without envVars, still parse") {
    assertEquals("""{"@type":"Modules","args":["--no-color"]}""".parseJson[CliClientMessage], CliClientMessage.Modules(Seq("--no-color"), Map.empty))
    assertEquals("""{"@type":"Shutdown"}""".parseJson[CliClientMessage], CliClientMessage.Shutdown(Map.empty))
  }

  test("every message carries the client's envVars") {
    val env = Map("NO_COLOR" -> "1")
    val message = """{"@type":"Tasks","args":[],"envVars":{"NO_COLOR":"1"}}""".parseJson[CliClientMessage]
    assertEquals(message, CliClientMessage.Tasks(Seq.empty, env))
    assertEquals(message.envVars, env)
  }
}
