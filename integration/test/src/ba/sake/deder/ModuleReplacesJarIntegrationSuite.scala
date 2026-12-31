package ba.sake.deder

class ModuleReplacesJarIntegrationSuite extends BaseIntegrationSuite {

  test("a module replaces the released JAR of the same library that another dependency needs") {
    withTestProject("sample-projects/module-replaces-jar") { projectPath =>
      def run(task: String, module: String) = {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", task, "-m", module)
        (res.exitCode, res.out.text() + res.err.text())
      }

      Seq("compileClasspath", "runClasspath").foreach { task =>
        val (exitCode, app) = run(task, "app")
        assertEquals(exitCode, 0, app)
        assert(app.contains("os-lib_3-0.11.6.jar"), app)
        assert(!app.contains("geny_3-"), app)
        // doesn't depend on the geny module
        val (_, other) = run(task, "other")
        assert(other.contains("geny_3-"), other)
      }

      // only the released geny has it
      os.write(projectPath / "app/src/Old.scala", "class Old(old: geny.Generator[Int])")
      val (exitCode, out) = run("compile", "app")
      assert(exitCode != 0, out)
      assert(out.contains("type Generator is not a member of geny"), out)

      // published under another name, it's a different library
      val build = projectPath / "deder.pkl"
      os.write.over(build, os.read(build).replace("artifactId = \"geny\"", "artifactId = \"my-geny\""))
      val (renamedExitCode, renamedOut) = run("compile", "app")
      assertEquals(renamedExitCode, 0, renamedOut)
    }
  }
}
