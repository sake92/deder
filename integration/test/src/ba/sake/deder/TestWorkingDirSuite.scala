package ba.sake.deder

class TestWorkingDirSuite extends BaseIntegrationSuite {

  test("tests start in the root of their module") {
    withTestProject("sample-projects/layout-maven") { project =>
      os.write(
        project / "backend/src/test/scala/WorkingDirSuite.scala",
        """import java.nio.file.{Files, Path}
          |class WorkingDirSuite extends munit.FunSuite {
          |  test("relative paths start from the module root") {
          |    assert(Files.exists(Path.of("src/test/resources/test-data.txt")), Path.of("").toAbsolutePath.toString)
          |  }
          |}
          |""".stripMargin
      )
      val res = executeDederCommand(project, "exec", "--no-color", "-t", "test", "WorkingDirSuite")
      assertEquals(res.exitCode, 0, res.out.text() + res.err.text())
      assert(clue(res.out.text() + res.err.text()).contains("1 passed"))
    }
  }
}
