package ba.sake.deder.tuidashboard.app

class TuiConfigSuite extends munit.FunSuite {

  test("defaults") {
    val config = TuiConfig.parse(Seq.empty)
    assertEquals(config, Right(TuiConfig(".deder/server-tooling.sock", 1000)))
  }

  test("flags override defaults") {
    val config = TuiConfig.parse(Seq("--socket", "/tmp/x.sock", "--poll-ms", "2000"))
    assertEquals(config, Right(TuiConfig("/tmp/x.sock", 2000)))
  }

  test("invalid and unknown flags are rejected") {
    assert(TuiConfig.parse(Seq("--poll-ms", "soon")).isLeft)
    assert(TuiConfig.parse(Seq("--pol-ms", "2000")).isLeft)
  }
}
