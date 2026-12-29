package ba.sake.deder.tooling

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{Channels, SocketChannel}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import scala.util.Using
import ba.sake.tupson.{*, given}
import ba.sake.ekser.{Peer, RpcContext, RpcException, RpcResult, RpcRoutes, UnixSocket}
import ba.sake.deder.core.ProjectContext

/** The Tooling Protocol over a real Unix socket, the way `deder api` and `nc -U` talk to it: lines in, lines out. */
class ToolingServerSuite extends munit.FunSuite {

  // stand-ins for the generated routes, whose params decoding ToolingRoutesSuite covers
  private val routes = RpcRoutes {
    case "server/info" => RpcResult("info")
    case "requests/get" =>
      case class Params(requestId: String) derives JsonRW
      val params = RpcContext.current.paramsAs[Params]
      Thread.sleep(200) // still running when the client stops sending
      throw RpcException(JsonRpc.notFound("request", s"Request not found: ${params.requestId}"))
    case "tasks/run" =>
      case class Params(task: String) derives JsonRW
      RpcResult(RpcContext.current.paramsAs[Params].task)
    case "caches/purge" => RpcResult("purged")
  }

  /** Sends the lines, then half-closes, like `deder api` when stdin ends. Returns every line the server sent back. */
  private def exchange(lines: String*): Seq[Json] = {
    val dir = Files.createTempDirectory("dtp")
    val socket = dir.resolve("t.sock")
    val handler = ToolingSocketServer.handler(routes, ProjectContext(os.Path(dir)))
    Using.resource(UnixSocket.serve(socket)(conn => Peer(conn, handler))) { _ =>
      Using.resource(SocketChannel.open(StandardProtocolFamily.UNIX)) { channel =>
        channel.connect(UnixDomainSocketAddress.of(socket))
        val out = Channels.newOutputStream(channel)
        out.write(lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8))
        out.flush()
        channel.shutdownOutput()
        val text = String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8)
        text.linesIterator.filter(_.nonEmpty).map(_.parseJson[Json]).toSeq
      }
    }
  }

  private def field(json: Json, name: String): Json = json match {
    case Json.Obj(fields) => fields.getOrElse(name, Json.Null)
    case _                => Json.Null
  }

  private def byId(responses: Seq[Json]): Map[Json, Json] = responses.map(r => field(r, "id") -> r).toMap

  private def code(response: Json): Json = field(field(response, "error"), "code")

  test("answers every request sent before the client stopped sending, also slow ones") {
    val responses = byId(
      exchange(
        """{"jsonrpc":"2.0","id":1,"method":"server/info"}""",
        """{"jsonrpc":"2.0","id":2,"method":"requests/get","params":{"requestId":"r1"}}"""
      )
    )
    assertEquals(field(responses(Json.Num("1")), "result"), Json.Str("info"))
    assertEquals(
      responses(Json.Num("2")),
      """{"jsonrpc":"2.0","id":2,"error":{"code":-32001,"message":"Request not found: r1","data":{"kind":"request"}}}"""
        .parseJson[Json]
    )
  }

  test("ids are strings or integers, echoed back as sent") {
    val responses = byId(
      exchange(
        """{"jsonrpc":"2.0","id":"a-1","method":"server/info"}""",
        """{"jsonrpc":"2.0","id":17000000000123,"method":"server/info"}"""
      )
    )
    assertEquals(responses.keySet, Set[Json](Json.Str("a-1"), Json.Num("17000000000123")))
  }

  test("a request without id is a notification, and gets no response") {
    val responses = exchange(
      """{"jsonrpc":"2.0","method":"caches/purge"}""",
      """{"jsonrpc":"2.0","id":1,"method":"server/info"}"""
    )
    assertEquals(responses.map(field(_, "id")), Seq(Json.Num("1")))
  }

  test("invalid input gets the standard error codes") {
    val responses = byId(
      exchange(
        """{"jsonrpc":"2.0","id":1,"method":"nope/x"}""",
        """{"jsonrpc":"2.0","id":2,"method":"tasks/run"}""",
        """{"jsonrpc":"2.0","id":3,"method":"tasks/run","params":{"task":1}}""",
        """{"id":4,"method":"server/info"}"""
      )
    )
    assertEquals(code(responses(Json.Num("1"))), Json.Num("-32601"))
    assertEquals(code(responses(Json.Num("2"))), Json.Num("-32602"))
    assertEquals(code(responses(Json.Num("3"))), Json.Num("-32602"))
    assertEquals(code(responses(Json.Num("4"))), Json.Num("-32600"))
    assertEquals(code(exchange("not json").head), Json.Num("-32700"))
  }

  test("a batch gets one array of responses") {
    val responses = exchange(
      """[{"jsonrpc":"2.0","id":1,"method":"server/info"},{"jsonrpc":"2.0","id":2,"method":"server/info"}]"""
    )
    responses match {
      case Seq(Json.Arr(items)) => assertEquals(items.map(field(_, "id")).toSet, Set[Json](Json.Num("1"), Json.Num("2")))
      case other                => fail(s"expected one array, got $other")
    }
  }
}
