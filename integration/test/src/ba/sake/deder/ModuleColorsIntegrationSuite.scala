package ba.sake.deder

class ModuleColorsIntegrationSuite extends BaseIntegrationSuite {

  private def moduleColor(output: String, moduleId: String): Option[String] =
    s"\u001b\\[38;2;(\\d+;\\d+;\\d+)m${moduleId}\u001b".r.findFirstMatchIn(output).map(_.group(1))

  private def run(projectPath: os.Path, env: Map[String, String], args: String*): String = {
    val res = executeDederCommandWithEnv(projectPath, env, args*)
    res.out.text() + res.err.text()
  }

  test("module listings show modules in their exec log colors, and plain text when asked or piped") {
    withTestProject("sample-projects/multi") { projectPath =>
      // stdout is a pipe here: the client asks for plain text
      val piped = run(projectPath, Map.empty, "modules")
      assert(!piped.contains("\u001b["), s"piped output should be plain: $piped")
      assert(piped.linesIterator.exists(_.startsWith("backend")), piped)

      val noColorEnv = run(projectPath, Map("FORCE_COLOR" -> "1", "NO_COLOR" -> "1"), "modules")
      assert(!noColorEnv.contains("\u001b["), s"NO_COLOR should win over FORCE_COLOR: $noColorEnv")
      val noColorFlag = run(projectPath, Map("FORCE_COLOR" -> "1"), "tasks", "-m", "backend", "--no-color")
      assert(!noColorFlag.contains("\u001b["), s"--no-color should win over FORCE_COLOR: $noColorFlag")

      if !sys.env.contains("NO_COLOR") then {
        val listingColor = moduleColor(run(projectPath, Map("FORCE_COLOR" -> "1"), "modules"), "backend")
        val tasksColor = moduleColor(run(projectPath, Map("FORCE_COLOR" -> "1"), "tasks", "-m", "backend"), "backend")
        executeDederCommand(projectPath, "clean", "-m", "backend", "-t", "compile")
        val execColor = moduleColor(
          run(projectPath, Map("FORCE_COLOR" -> "1"), "exec", "-t", "compile", "-m", "backend"),
          "backend"
        )
        assert(execColor.isDefined, "exec logs should color the [backend] prefix")
        assertEquals(listingColor, execColor)
        assertEquals(tasksColor, execColor)
      }
    }
  }
}
