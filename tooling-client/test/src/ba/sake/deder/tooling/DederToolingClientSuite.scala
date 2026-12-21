package ba.sake.deder.tooling

import java.io.{BufferedReader, InputStreamReader}
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{Channels, ServerSocketChannel}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Using
import ba.sake.tupson.{*, given}
import ba.sake.deder.tooling.client.{DederToolingClient, DederToolingException}
import ba.sake.deder.tooling.protocol.models.*

class DederToolingClientSuite extends munit.FunSuite {

  /** Answers one request with `response`, returns the request line it received. */
  private def withServer(response: String)(f: DederToolingClient => Unit): String = {
    val dir = Files.createTempDirectory("dtp")
    val socket = dir.resolve("t.sock")
    val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
    server.bind(UnixDomainSocketAddress.of(socket))
    @volatile var received = ""
    val thread = Thread.ofVirtual().start { () =>
      Using.resource(server.accept()) { channel =>
        val reader = BufferedReader(InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
        received = reader.readLine()
        val out = Channels.newOutputStream(channel)
        out.write((response + "\n").getBytes(StandardCharsets.UTF_8))
        out.flush()
      }
    }
    try f(DederToolingClient(socket))
    finally {
      thread.join(5000)
      server.close()
      Files.deleteIfExists(socket)
      Files.deleteIfExists(dir)
    }
    received
  }

  test("sends a JSON-RPC request and reads the typed result") {
    val request = withServer("""{"jsonrpc":"2.0","id":1,"result":{"requestId":"r7"}}""") { client =>
      assertEquals(client.tasksRun("compile", Seq("app")).requestId, "r7")
    }
    val json = request.parseJson[Json]
    val expected =
      """{"jsonrpc":"2.0","id":1,"method":"tasks/run","params":{"task":"compile","moduleIds":["app"],"args":[]}}"""
    assertEquals(json, expected.parseJson[Json])
  }

  test("methods without params send no params") {
    val request = withServer("""{"jsonrpc":"2.0","id":1,"result":[]}""") { client =>
      assertEquals(client.pluginsList(), Seq.empty)
    }
    assertEquals(request.parseJson[Json], """{"jsonrpc":"2.0","id":1,"method":"plugins/list"}""".parseJson[Json])
  }

  test("a JSON-RPC error becomes a DederToolingException with its code") {
    withServer("""{"jsonrpc":"2.0","id":1,"error":{"code":-32001,"message":"Request not found","data":null}}""") {
      client =>
        val e = intercept[DederToolingException](client.requestsGet("nope"))
        assertEquals(e.code, -32001)
        assertEquals(e.getMessage, "requests/get: Request not found")
    }
  }

  test("values added by a newer server decode to the fallback cases") {
    val page = """{"next":3,"finished":false,"truncated":false,"newField":1,"entries":[
      {"kind":"Log","seq":0,"time":"2027-01-10T10:00:00Z","level":"VERBOSE","message":"hi","moduleId":null},
      {"kind":"TestsFinished","seq":1,"time":"2027-01-10T10:00:00Z","passed":3}
    ]}""".parseJson[OutputPage]
    assertEquals(page.entries.collect { case l: Log => l.level }, Seq(LogLevel.Unknown))
    assertEquals(page.entries.collect { case u: UnknownOutputEntry => u.kind }, Seq("TestsFinished"))
    // its other fields are kept
    assertEquals(page.entries.collect { case u: UnknownOutputEntry => u.rest.keySet.contains("passed") }, Seq(true))
    val req = """{"requestId":"r1","caller":"cli","task":"compile","startTime":"2027-01-10T10:00:00Z",
      "state":"PAUSED","moduleIds":[],"lockProgress":null,"stageProgress":null,"finished":null}""".parseJson[Request]
    assertEquals(req.state, RequestState.Unknown)
  }

  test("watchProcess runs the callback once the process exits") {
    val javaBin = ProcessHandle.current().info().command().get()
    val process = ProcessBuilder(javaBin, "-version").redirectErrorStream(true).start()
    val exited = java.util.concurrent.CountDownLatch(1)
    DederToolingClient.watchProcess(process.pid(), () => exited.countDown())
    process.getInputStream.readAllBytes()
    assert(exited.await(30, java.util.concurrent.TimeUnit.SECONDS), "callback not called after the process exited")
  }

  test("watchProcess runs the callback right away when the process is already gone") {
    val javaBin = ProcessHandle.current().info().command().get()
    val process = ProcessBuilder(javaBin, "-version").redirectErrorStream(true).start()
    process.getInputStream.readAllBytes()
    process.waitFor()
    val exited = java.util.concurrent.CountDownLatch(1)
    DederToolingClient.watchProcess(process.pid(), () => exited.countDown())
    assert(exited.await(10, java.util.concurrent.TimeUnit.SECONDS), "callback not called for a dead process")
  }
}
