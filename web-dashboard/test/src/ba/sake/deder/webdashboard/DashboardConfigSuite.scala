package ba.sake.deder.webdashboard

class DashboardConfigSuite extends munit.FunSuite {

  test("defaults") {
    val config = DashboardConfig.parse(Seq.empty)
    assertEquals(config.map(_.port), Right(9292))
    assertEquals(config.map(_.socket), Right(".deder/server-tooling.sock"))
  }

  test("flags override defaults") {
    val args = Seq("--port", "8080", "--host", "0.0.0.0", "--socket", "/tmp/x.sock", "--refresh-ms", "500")
    val config = DashboardConfig.parse(args)
    assertEquals(config.map(_.port), Right(8080))
    assertEquals(config.map(_.host), Right("0.0.0.0"))
    assertEquals(config.map(_.socket), Right("/tmp/x.sock"))
    assertEquals(config.map(_.statsRefreshIntervalMs), Right(500))
  }

  test("invalid and unknown flags are rejected") {
    assert(DashboardConfig.parse(Seq("--port", "abc")).isLeft)
    assert(DashboardConfig.parse(Seq("--prot", "8080")).isLeft)
  }
}
