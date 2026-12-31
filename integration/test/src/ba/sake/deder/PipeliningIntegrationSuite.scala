package ba.sake.deder

class PipeliningIntegrationSuite extends BaseIntegrationSuite {

  private def exec(projectPath: os.Path, args: String*): (exitCode: Int, output: String) = {
    val res = executeDederCommand(projectPath, Seq("exec", "--no-color") ++ args*)
    (res.exitCode, res.out.text() + res.err.text())
  }

  private def replaceIn(file: os.Path, from: String, to: String): Unit = {
    val content = os.read(file)
    assert(content.contains(from), s"'$from' not in $file")
    os.write.over(file, content.replace(from, to))
  }

  test("modules compile against the early output of others, also after changes") {
    withTestProject("sample-projects/pipelining") { projectPath =>
      def runApp() = exec(projectPath, "-t", "run", "-m", "app")
      def compile() = exec(projectPath, "-t", "compile")
      def earlyJar(module: String) = projectPath / ".deder/out" / module / "compile/early/early.jar"

      val first = runApp()
      assert(first.output.contains("41 removable 42"), first.output)
      assert(os.exists(earlyJar("core")), "Expected early output of core")

      // The first build compiled `service` against the early JAR of `core`, this one sees its class files.
      val noop = compile()
      assert(!noop.output.contains("Compiling"), noop.output)

      // a changed signature
      replaceIn(projectPath / "core/src/Removable.scala", "def text: String = \"removable\"", "def text: Int = 7")
      val changed = runApp()
      assert(changed.output.contains("41 7 42"), changed.output)

      // Zinc keeps the TASTy of a removed class in the early JAR
      os.remove(projectPath / "core/src/Removable.scala")
      val removed = compile()
      assert(removed.exitCode != 0, removed.output)
      assert(removed.output.contains("Removable is not a member of core"), removed.output)
    }
  }

  test("a module isn't successful when one it started with fails after its early output") {
    withTestProject("sample-projects/pipelining") { projectPath =>
      val brokenFile = projectPath / "core/src/Broken.scala"
      // found only after the types are known
      os.write(brokenFile, "package core\n\ntrait Shape { def area: Int }\nclass Circle extends Shape\n")
      val broken = exec(projectPath, "-t", "compile", "-m", "service")
      assert(broken.exitCode != 0, broken.output)
      assert(broken.output.contains("Broken.scala"), broken.output)

      os.remove(brokenFile)
      val fixed = exec(projectPath, "-t", "run", "-m", "app")
      assert(fixed.output.contains("41 removable 42"), fixed.output)
    }
  }
}
