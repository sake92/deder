package ba.sake.deder

/** Modules of the build used as annotation processors and Scala compiler plugins. */
class CompilerPluginModulesIntegrationSuite extends BaseIntegrationSuite {

  private def run(projectPath: os.Path, args: String*): (exitCode: Int, output: String) = {
    val res = executeDederCommand(projectPath, Seq("exec", "--no-color") ++ args*)
    (res.exitCode, res.out.text() + res.err.text())
  }

  private def replaceIn(file: os.Path, from: String, to: String): Unit = {
    val content = os.read(file)
    assert(content.contains(from), s"'$from' not in $file")
    os.write.over(file, content.replace(from, to))
  }

  test("a module is an annotation processor, and changing it recompiles the modules that use it") {
    withTestProject("sample-projects/annotation-processor-modules") { projectPath =>
      val first = run(projectPath, "-t", "run", "-m", "app")
      assertEquals(first.exitCode, 0, first.output)
      assert(first.output.contains("hello v1"), first.output)

      // only for the compiler
      val classpath = run(projectPath, "-t", "runClasspath", "-m", "app")
      assert(!classpath.output.replace('\\', '/').contains("out/processor/"), classpath.output)

      val noop = run(projectPath, "-t", "compile", "-m", "app")
      assert(!noop.output.contains("Compiling"), noop.output)

      replaceIn(projectPath / "processor/src/processor/HelloProcessor.java", "hello v1", "hello v2")
      val changed = run(projectPath, "-t", "run", "-m", "app")
      assert(changed.output.contains("hello v2"), changed.output)

      // a module that the processor depends on
      replaceIn(projectPath / "naming/src/naming/Naming.java", "\"Generated\"", "\"Renamed\"")
      val renamed = run(projectPath, "-t", "compile", "-m", "app")
      assert(renamed.exitCode != 0, renamed.output)
      assert(renamed.output.contains("Main.java:5"), renamed.output)
    }
  }

  test("a module is a Scala compiler plugin, in Scala 2 and 3, also after it changes") {
    withTestProject("sample-projects/scalac-plugin-modules") { projectPath =>
      def compile() = run(projectPath, "-t", "compile", "-m", "app2", "-m", "app3")
      def assertWarnings(output: String, version: String): Unit =
        Seq("app2", "app3").foreach { app =>
          assert(output.linesIterator.exists(l => l.contains(s"[$app]") && l.contains(s"bad name $version")), output)
        }

      assertWarnings(compile().output, "v1")

      val noop = compile()
      assert(!noop.output.contains("Compiling"), noop.output)

      // more than once: the server can still have the JAR of the previous version open
      Seq("v1" -> "v2", "v2" -> "v3").foreach { (from, to) =>
        Seq("plugin2", "plugin3").foreach { plugin =>
          replaceIn(projectPath / plugin / "src" / plugin / "NamesPlugin.scala", from, to)
        }
        assertWarnings(compile().output, to)
      }

      os.remove(projectPath / "plugin3/resources/plugin.properties")
      val noDescriptor = run(projectPath, "-t", "compile", "-m", "app3")
      assert(noDescriptor.exitCode != 0, noDescriptor.output)
      assert(noDescriptor.output.contains("its resources have no scalac-plugin.xml"), noDescriptor.output)
    }
  }
}
