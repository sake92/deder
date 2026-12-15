package ba.sake.deder.tuidashboard.model

import ba.sake.tupson.{*, given}
import ba.sake.deder.tooling.protocol.models.*

class DederApiSuite extends munit.FunSuite {

  private def format(entry: String) = DederApi.formatEntry(entry.parseJson[OutputEntry])

  private val time = "\"time\":\"2027-01-10T10:00:00Z\""

  test("output entries become readable log lines") {
    assertEquals(format(s"""{"kind":"Output","seq":0,$time,"text":"done"}"""), Some("done"))
    assertEquals(
      format(s"""{"kind":"Log","seq":1,$time,"level":"INFO","moduleId":"app","message":"Compiling 3 files"}"""),
      Some("[INFO] [app] Compiling 3 files")
    )
    assertEquals(
      format(
        s"""{"kind":"CompileDiagnostic","seq":2,$time,"moduleId":"app","severity":"ERROR","path":"A.scala","line":3,"column":5,"message":"Not found: x"}"""
      ),
      Some("[ERROR] [app] A.scala:3:5 Not found: x")
    )
  }

  test("noisy and unknown entry kinds are skipped") {
    assertEquals(
      format(s"""{"kind":"TaskProgress","seq":3,$time,"moduleId":"app","task":"compile","progress":1,"total":2}"""),
      None
    )
    assertEquals(format(s"""{"kind":"SomethingNew","seq":4,$time}"""), None)
  }
}
