package ba.sake.deder

import scala.concurrent.duration.*
import scala.util.Properties
import ba.sake.tupson.*
import ba.sake.deder.core.MultiModuleResults

class ScalaJsIntegrationSuite extends BaseIntegrationSuite {

  // default command is compile
  // and the logs go to stderr!
  test("deder should compile scalajs project") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      locally {
        val dederOutputJson = executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "compileClasspath", "--format", "json").out.text()
        val dederOutput = dederOutputJson.parseJson[MultiModuleResults[Seq[String]]]
        val frontendCompileClasspath = dederOutput.results("frontend")
        assert(frontendCompileClasspath(0).endsWith("/.deder/out/frontend/compile/classes"))
        assert(frontendCompileClasspath.exists(_.contains("scala3-library_sjs1_3-3.7.1.jar")))
        assert(frontendCompileClasspath.exists(_.contains("scalajs-library_2.13-1.22.0.jar")))
        assert(frontendCompileClasspath.exists(_.matches(".*scala-library-2\\.13\\.\\d+\\.jar")))
        assert(frontendCompileClasspath.exists(_.contains("scalajs-javalib-1.22.0.jar")))
        assert(frontendCompileClasspath.exists(_.contains("scalajs-scalalib_2.13")))
      }
      locally {
        val dederOutput = executeDederCommand(projectPath, "exec").err.text()
        assert(dederOutput.contains("Executing 'compile' task on modules: frontend, frontend-test"))
        val compilingCount = dederOutput.linesIterator.count(_.matches(".*Compiling .* source to .*"))
        assertEquals(compilingCount, 1)
      }
    }
  }

  test("deder should fastLinkJs scalajs project") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      locally {
        executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "fastLinkJs")
        val shell = if Properties.isWin then Seq("cmd.exe", "/C") else Seq("bash", "-c")
        val command = s"node .deder/out/frontend/fastLinkJs/main.js"
        val cmd = shell ++ Seq(command)
        val res = os.proc(cmd).call(cwd = projectPath, stderr = os.Pipe)
        val resText = res.out.text()
        assert(resText.contains("Hello, Scala.js!"))
      }
    }
  }

  test("deder should fullLinkJs scalajs project") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      locally {
        executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "fullLinkJs")
        val shell = if Properties.isWin then Seq("cmd.exe", "/C") else Seq("bash", "-c")
        val command = s"node .deder/out/frontend/fullLinkJs/main.js"
        val cmd = shell ++ Seq(command)
        val res = os.proc(cmd).call(cwd = projectPath, stderr = os.Pipe)
        val resText = res.out.text()
        assert(resText.contains("Hello, Scala.js!"))
      }
    }
  }

  test("deder should linkJs scalajs project with custom config") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      locally {
        executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "linkJs")
        val shell = if Properties.isWin then Seq("cmd.exe", "/C") else Seq("bash", "-c")
        val command = s"node .deder/out/frontend/linkJs/main.js"
        val cmd = shell ++ Seq(command)
        val res = os.proc(cmd).call(cwd = projectPath, stderr = os.Pipe)
        val resText = res.out.text()
        assert(resText.contains("Hello, Scala.js!"))
        // Verify the custom JS header was included
        val mainJsPath = projectPath / ".deder" / "out" / "frontend" / "linkJs" / "main.js"
        val mainJsContent = os.read(mainJsPath)
        assert(
          mainJsContent.contains("// My custom header"),
          s"Expected custom JS header in output, got: ${mainJsContent.take(200)}"
        )
        // Verify source maps are NOT emitted (we set sourceMap = false in linkerConfig)
        val sourceMapPath = projectPath / ".deder" / "out" / "frontend" / "linkJs" / "main.js.map"
        assert(!os.exists(sourceMapPath), "Expected no source map file since sourceMap=false in linkerConfig")
      }
    }
  }

  test("deder should runJs scalajs project") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      locally {
        val res = executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "runJs")
        val outText = res.out.text()
        assert(outText.contains("Hello, Scala.js!"))
      }
    }
  }

  test("deder should test scalajs project") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      val res = executeDederCommand(projectPath, "exec", "-t", "test")
      val outText = res.out.text()
      assert(
        outText.contains("Tests: 1 failed, 1 skipped, 1 passed"),
        s"Expected test output to contain 'Tests: 1 failed, 1 skipped, 1 passed', got: ${outText}"
      )
      // tests are grouped by their suite, so the Re-run hint selects the failing test
      assert(outText.contains("Suites: 1 failed, 1 passed"), s"Expected 2 suites, got: ${outText}")
      val rerun = """deder exec -t test -m frontend-test "ba.sake.deder.scalajstest.JsTestSuite2#failing test""""
      assert(outText.contains(rerun), s"Expected Re-run hint '$rerun', got: ${outText}")
      assertEquals(res.exitCode, 1, s"Expected exit code 1, got ${res.exitCode}")
    }
  }

}
