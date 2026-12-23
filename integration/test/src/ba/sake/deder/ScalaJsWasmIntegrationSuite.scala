package ba.sake.deder

class ScalaJsWasmIntegrationSuite extends BaseIntegrationSuite {

  test("deder should link scalajs project to WebAssembly") {
    withTestProject("sample-projects/scalajs-wasm") { projectPath =>
      executeDederCommand(projectPath, "exec", "-m", "app", "-t", "fastLinkJs")
      val outDir = projectPath / ".deder" / "out" / "app" / "fastLinkJs"
      assert(os.exists(outDir / "main.wasm"), s"Expected main.wasm in ${os.list(outDir)}")

      // the Wasm backend needs a Wasm 3.0 engine, Node.js 25+
      val nodeMajor = os.proc("node", "--version").call().out.trim().stripPrefix("v").takeWhile(_.isDigit).toInt
      assume(nodeMajor >= 25, s"Running Scala.js Wasm output needs Node.js 25+, found $nodeMajor")
      val res = executeDederCommand(projectPath, "exec", "-m", "app", "-t", "runJs")
      assert(res.out.text().contains("Hello, Scala.js Wasm!"), res.out.text())
    }
  }

}
