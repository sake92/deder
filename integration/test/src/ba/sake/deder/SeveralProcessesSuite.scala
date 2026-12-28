package ba.sake.deder

/** Tasks that ask the client to run a process in each module, e.g. `fix` and `fixCheck`. */
class SeveralProcessesSuite extends BaseIntegrationSuite {

  private val fixedSource = "object Main { def main(args: Array[String]): Unit = println(\"hello\") }\n"
  // `final` is redundant on an object
  private val badSource = s"final $fixedSource"

  /** A project with modules `a` and `b`. */
  private def withScalafixProject(aSource: String, bSource: String)(test: os.Path => Unit): Unit =
    withTestProject("sample-projects/multi") { projectPath =>
      val amends = os.read.lines(projectPath / "deder.pkl").head
      os.write.over(
        projectPath / "deder.pkl",
        s"""$amends
           |local const a: ScalaModule = new { id = "a" scalaVersion = "3.7.1" }
           |local const b: ScalaModule = new { id = "b" scalaVersion = "3.7.1" }
           |modules { a b }
           |""".stripMargin
      )
      os.write.over(projectPath / ".scalafix.conf", "rules = [RedundantSyntax]\n")
      os.write.over(projectPath / "a/src/Main.scala", aSource, createFolders = true)
      os.write.over(projectPath / "b/src/Main.scala", bSource, createFolders = true)
      test(projectPath)
    }

  test("fixCheck fails if only the last module has a problem") {
    withScalafixProject(aSource = fixedSource, bSource = badSource) { projectPath =>
      val res = executeDederCommand(projectPath, "exec", "-t", "fixCheck")
      val output = res.out.text() + res.err.text()
      assert(res.exitCode != 0, output)
      assert(res.out.text().replace('\\', '/').contains("b/src/Main.scala"), output)
    }
  }

  test("fix rewrites all modules, and the exit code and output of a process are kept") {
    withScalafixProject(aSource = badSource, bSource = badSource) { projectPath =>
      val fix = executeDederCommand(projectPath, "exec", "-t", "fix")
      assertEquals(fix.exitCode, 0, fix.err.text())
      Seq("a", "b").foreach { m =>
        assertEquals(os.read(projectPath / m / "src/Main.scala"), fixedSource, s"module $m")
      }
      assertEquals(executeDederCommand(projectPath, "exec", "-t", "fixCheck").exitCode, 0)

      // only the output of the app, without a task summary
      val run = executeDederCommand(projectPath, "exec", "-t", "run", "-m", "a")
      assertEquals(run.exitCode, 0, run.err.text())
      assertEquals(run.out.text().trim, "hello")
      assert(!run.err.text().contains("Finished in"), run.err.text())
    }
  }
}
