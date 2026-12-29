package ba.sake.deder

/** `deder new`: the templates must build and pass their tests. */
class NewProjectIntegrationSuite extends NewProjectSupport {

  test("hello template builds, runs and passes its tests") {
    withNewProject("hello") { projectPath =>
      assert(os.exists(projectPath / ".gitignore"))
      assert(os.read(projectPath / "app/src/Main.scala").startsWith("package myhello"))

      val test = executeDederCommand(projectPath, "exec", "--no-color", "-t", "test")
      assert(test.exitCode == 0, test.out.text() + test.err.text())
      assert(test.out.text().contains("Tests: 1 passed"), test.out.text())

      val run = executeDederCommand(projectPath, "exec", "--no-color", "-t", "run", "-m", "app")
      assert(run.exitCode == 0, run.out.text() + run.err.text())
      assert(run.out.text().contains("Hello, Deder!"), run.out.text())
    }
  }

  test("plugin template builds") {
    withNewProject("plugin", "--package", "com.acme.greeter") { projectPath =>
      val impl = projectPath / "src/MyPluginImpl.scala"
      assert(os.read(impl).startsWith("package com.acme.greeter"))
      assert(os.read(projectPath / "resources/META-INF/services/ba.sake.deder.plugin.DederPlugin").trim ==
        "com.acme.greeter.MyPluginImpl")
      assert(os.read(projectPath / "pkl/MyPlugin.pkl").contains("""id = "my-plugin""""))

      val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile")
      assert(res.exitCode == 0, res.out.text() + res.err.text())
    }
  }

  test("refuses a non-empty directory, an unknown template and an invalid name") {
    val dir = RepoRoot.path / "tmp" / s"new-errors-${System.nanoTime()}"
    os.makeDir.all(dir / "taken")
    os.write(dir / "taken/file.txt", "x")

    val taken = executeDederCommand(dir, "new", "taken")
    assert(taken.exitCode == 1)
    assert(taken.err.text().contains("already exists and is not an empty directory"), taken.err.text())

    val template = executeDederCommand(dir, "new", "app", "-t", "nope")
    assert(template.exitCode == 1)
    assert(template.err.text().contains("Unknown template 'nope'"), template.err.text())

    val name = executeDederCommand(dir, "new", "1app")
    assert(name.exitCode == 1)
    assert(name.err.text().contains("Invalid project name"), name.err.text())

    // no server started, nothing created
    assert(os.list(dir).map(_.last) == Seq("taken"))
  }
}
