package ba.sake.deder

class CompletionIntegrationSuite extends BaseIntegrationSuite {

  private def complete(dir: os.Path, line: String): os.CommandResult =
    executeDederCommand(dir, "complete", "-s", "bash", "-c", line, "-p", line.length.toString)

  test("completion works outside a project without starting a server") {
    val dir = os.temp.dir(prefix = "deder-no-project")
    try {
      for shell <- Seq("bash", "zsh", "fish", "powershell") do {
        val script = executeDederCommand(dir, "complete", "-s", shell, "-o")
        assertEquals(script.exitCode, 0, script.err.text())
        assert(script.out.text().contains(s"deder complete -s $shell -c"), script.out.text())
      }

      val commands = complete(dir, "deder ")
      assertEquals(commands.exitCode, 0, commands.err.text())
      assert(commands.out.text().split("\\s+").toSet.contains("exec"), commands.out.text())
      assertEquals(complete(dir, "deder ex").out.text().trim, "exec")
      assertEquals(complete(dir, "deder exec -m ").out.text().trim, "")

      val badShell = executeDederCommand(dir, "complete", "-s", "nope", "-o")
      assertEquals(badShell.exitCode, 1)
      assert(badShell.err.text().contains("Unknown shell 'nope'"), badShell.err.text())

      assert(!os.exists(dir / ".deder"), s"stray .deder created in $dir")
    } finally os.remove.all(dir)
  }

  test("completion inside a project completes modules from the server") {
    withTestProject(os.RelPath("sample-projects/multi")) { projectPath =>
      val script = executeDederCommand(projectPath, "complete", "-s", "zsh", "-o")
      assertEquals(script.exitCode, 0, script.err.text())
      assert(script.out.text().startsWith("#compdef deder"), script.out.text())

      // command names are completed by the client itself, before any server is started
      assertEquals(complete(projectPath, "deder ex").out.text().trim, "exec")
      assert(!os.exists(projectPath / ".deder/server.lock"), "server started just to complete a command name")

      val modules = complete(projectPath, "deder exec -m fro")
      assertEquals(modules.exitCode, 0, modules.err.text())
      assertEquals(modules.out.text().trim, "frontend")
    }
  }
}
