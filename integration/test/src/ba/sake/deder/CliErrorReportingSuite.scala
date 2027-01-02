package ba.sake.deder

class CliErrorReportingSuite extends BaseIntegrationSuite {

  private val multiProjectPath = os.RelPath("sample-projects/multi")

  test("compile summary shows the upstream module whose errors skipped the selected module") {
    withTestProject(multiProjectPath) { projectPath =>
      val commonFile = projectPath / "common/src/Common.scala"
      os.write.append(commonFile, "\nobject Broken { val x: Int = \"s\" }\n")
      val res = executeDederCommand(projectPath, "exec", "--no-color", "-m", "frontend")
      val out = res.out.text()
      assertEquals(res.exitCode, 1, out)
      assert(out.contains("Errors: 1"), out)
      assert(out.contains("FAILED common (1 error, 0 warnings)"), out)
      assert(out.contains("SKIPPED frontend (common failed)"), out)
    }
  }

  test("tasks, plan and plugins fail on a broken deder.pkl instead of showing stale data") {
    withTestProject(multiProjectPath) { projectPath =>
      // load a valid config first, so there is a "last good" state to fall back to
      assertEquals(executeDederCommand(projectPath, "modules").exitCode, 0)
      os.write.append(projectPath / "deder.pkl", "\nmodules {{{\n")
      for command <- Seq(Seq("tasks"), Seq("plugins"), Seq("plan", "-m", "common", "-t", "compile")) do {
        val res = executeDederCommand(projectPath, command*)
        val err = res.err.text()
        assertEquals(res.exitCode, 1, s"${command.mkString(" ")}: $err")
        assert(err.contains("Pkl Error"), s"${command.mkString(" ")}: $err")
      }
      val clean = executeDederCommand(projectPath, "clean", "-m", "common")
      val cleanOut = clean.out.text()
      assert(cleanOut.contains("deder.pkl has errors, using the last valid configuration"), cleanOut)
    }
  }

  test("duplicate module ids are named in the error") {
    withTestProject(multiProjectPath) { projectPath =>
      val pkl = projectPath / "deder.pkl"
      os.write.over(pkl, os.read(pkl).replace("id = \"frontend\"", "id = \"common\""))
      val res = executeDederCommand(projectPath, "modules")
      val err = res.err.text()
      assertEquals(res.exitCode, 1, err)
      assert(err.contains("Duplicate module ids in project: common."), err)
    }
  }

  test("running outside the project root fails fast without starting a server there") {
    withTestProject(multiProjectPath) { projectPath =>
      val subdir = projectPath / "common/src"
      val res = executeDederCommand(subdir, "exec")
      val err = res.err.text()
      assertEquals(res.exitCode, 1, err)
      assert(err.contains(s"The project root is $projectPath"), err)
      assert(!os.exists(subdir / ".deder"), s"stray .deder created in $subdir")
    }
  }

  test("mistyped options and help topics fail") {
    withTestProject(multiProjectPath) { projectPath =>
      for (command, expected) <- Seq(
          Seq("exec", "-t", "compile", "--wacth") -> "Did you mean '--watch'?",
          Seq("version", "--x") -> "Unknown argument '--x'",
          Seq("doctor", "--x") -> "Unknown argument '--x'",
          Seq("tool", "--lsit") -> "Unknown option '--lsit'",
          Seq("help", "-c", "nope") -> "Unknown command 'nope'",
          Seq("help", "--comand", "exec") -> "--comand"
        )
      do {
        val res = executeDederCommand(projectPath, command*)
        val err = res.err.text()
        assertEquals(res.exitCode, 1, s"${command.mkString(" ")}: $err")
        assert(err.contains(expected), s"${command.mkString(" ")}: $err")
      }
      for topic <- Seq("exec", "bsp", "new") do
        assertEquals(executeDederCommand(projectPath, "help", "-c", topic).exitCode, 0, topic)
    }
  }

  test("version, help and unknown commands work outside a project without creating .deder") {
    val dir = os.temp.dir(prefix = "deder-no-project")
    try {
      val version = executeDederCommand(dir, "version")
      assertEquals(version.exitCode, 0, version.err.text())
      assert(version.out.text().contains("Client version:"), version.out.text())
      assert(version.err.text().contains("server not started"), version.err.text())

      val help = executeDederCommand(dir, "help")
      assertEquals(help.exitCode, 0, help.err.text())
      assert(help.out.text().contains("Available commands:"), help.out.text())

      val unknownTopic = executeDederCommand(dir, "help", "-c", "nope")
      assertEquals(unknownTopic.exitCode, 1, unknownTopic.err.text())

      val unknown = executeDederCommand(dir, "versoin")
      assertEquals(unknown.exitCode, 1, unknown.err.text())
      assert(unknown.err.text().contains("Did you mean 'version'?"), unknown.err.text())

      val task = executeDederCommand(dir, "compile")
      assertEquals(task.exitCode, 1, task.err.text())
      assert(task.err.text().contains("run 'deder exec -t compile'"), task.err.text())

      assert(!os.exists(dir / ".deder"), s"stray .deder created in $dir")
    } finally os.remove.all(dir)
  }
}
