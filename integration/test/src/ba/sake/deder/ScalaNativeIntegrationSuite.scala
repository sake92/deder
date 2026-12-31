package ba.sake.deder

import scala.concurrent.duration.*
import scala.util.Properties

class ScalaNativeIntegrationSuite extends BaseIntegrationSuite {

  // default command is compile
  // and the logs go to stderr!
  test("deder should compile scalanative cli project") {
    withTestProject("sample-projects/scalanative") { projectPath =>
      locally {
        val dederOutput = executeDederCommand(projectPath, "exec").err.text()
        assert(dederOutput.contains("Executing 'compile' task on module"))
        val compilingCount = dederOutput.linesIterator.count(_.matches(".*Compiling .* source to .*"))
        assert(compilingCount >= 1)
      }
    }
  }

  test("deder should nativeLink cli project") {
    withTestProject("sample-projects/scalanative") { projectPath =>
      locally {
        executeDederCommand(projectPath, "exec", "-m", "cli", "-t", "nativeLink")
        val command = s"./.deder/out/cli/nativeLink/cli"
        val res = os.proc(command).call(cwd = projectPath, stderr = os.Pipe)
        val resText = res.out.text()
        assert(resText.contains("Hello from Scala Native!"))
        assert(clue(resText).contains("Allocated 42"))
      }
    }
  }

  test("multithreading is detected, unless it is set") {
    withTestProject("sample-projects/scalanative") { projectPath =>
      os.write.over(
        projectPath / "cli/src/ScalaNativeMain.scala",
        """@main def threads() = {
          |  val thread = new Thread(() => println("Hello from a thread!"))
          |  thread.start()
          |  thread.join()
          |}
          |""".stripMargin
      )
      executeDederCommand(projectPath, "exec", "-m", "cli", "-t", "nativeLink")
      val res = os.proc("./.deder/out/cli/nativeLink/cli").call(cwd = projectPath)
      assert(clue(res.out.text()).contains("Hello from a thread!"))

      val config = projectPath / "deder.pkl"
      val version = "scalaNativeVersion = \"0.5.10\""
      assert(os.read(config).contains(version))
      os.write.over(config, os.read(config).replace(version, s"$version\n    multithreading = false"))
      val failed = executeDederCommand(projectPath, "exec", "-m", "cli", "-t", "nativeLink")
      assertEquals(failed.exitCode, 1)
      assert(clue(failed.err.text() + failed.out.text()).contains("disabled multithreading support"))
    }
  }

  test("deder should test scalanative project") {
    withTestProject("sample-projects/scalanative") { projectPath =>
      val res = executeDederCommand(projectPath, "exec", "-t", "test")
      val outText = res.out.text()
      assert(
        outText.contains("Tests: 1 failed, 1 skipped, 1 passed"),
        s"Expected test output to contain 'Tests: 1 failed, 1 skipped, 1 passed', got: ${outText}"
      )
      // tests are grouped by their suite, so the Re-run hint selects the failing test
      assert(outText.contains("Suites: 1 failed, 1 passed"), s"Expected 2 suites, got: ${outText}")
      val rerun = """deder exec -t test -m cli-test "ba.sake.deder.scalanativetest.NativeTestSuite2#failing native test""""
      assert(outText.contains(rerun), s"Expected Re-run hint '$rerun', got: ${outText}")
      assertEquals(res.exitCode, 1, s"Expected exit code 1, got ${res.exitCode}")
    }
  }

}
