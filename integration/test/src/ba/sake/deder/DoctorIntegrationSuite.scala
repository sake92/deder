package ba.sake.deder

class DoctorIntegrationSuite extends BaseIntegrationSuite {

  private val multiProjectPath = os.RelPath("sample-projects/multi")

  test("doctor reports no problems for a healthy project") {
    withTestProject(multiProjectPath) { projectPath =>
      val result = executeDederCommand(projectPath, "doctor")
      val out = result.out.text()
      assertEquals(result.exitCode, 0, out)
      assert(out.contains("Client checks:"), out)
      assert(out.contains("[ OK ] server.properties: valid"), out)
      assert(out.contains("Server checks:"), out)
      assert(out.contains("[ OK ] deder.pkl: evaluated successfully"), out)
      assert(out.contains("No problems found."), out)
    }
  }

  test("doctor reports invalid server.properties without starting the server") {
    val props = Map("cancelGracePeriodMs" -> "-5", "logLevl" -> "debug")
    withTestProject(multiProjectPath, props) { projectPath =>
      val result = executeDederCommand(projectPath, "doctor")
      val out = result.out.text()
      assertEquals(result.exitCode, 1, out)
      assert(out.contains("[FAIL] server.properties: cancelGracePeriodMs=-5: must be >= 0"), out)
      assert(out.contains("[WARN] server.properties: Unknown property 'logLevl'"), out)
      assert(out.contains("Did you mean 'logLevel'?"), out)
      assert(out.contains("Skipping server checks"), out)
      assert(!out.contains("Server checks:"), out)
      assert(!os.exists(projectPath / ".deder/server.lock"), "server must not be started")
    }
  }

  test("doctor reports deder.pkl evaluation errors") {
    withTestProject(multiProjectPath) { projectPath =>
      os.write.append(projectPath / "deder.pkl", "\nbspEnabled = 42\n")
      val result = executeDederCommand(projectPath, "doctor")
      val out = result.out.text()
      assertEquals(result.exitCode, 1, out)
      assert(out.contains("Server checks:"), out)
      assert(out.contains("[FAIL] deder.pkl:"), out)
      assert(out.contains("Some checks failed"), out)
    }
  }
}
