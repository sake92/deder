package ba.sake.deder

class IncrementalCompileIntegrationSuite extends BaseIntegrationSuite {

  test("changing a macro implementation recompiles its call sites in downstream modules") {
    withTestProject("sample-projects/multi") { projectPath =>
      def writeMacro(value: String): Unit =
        os.write.over(
          projectPath / "common/src/KeyMacro.scala",
          s"""package common
             |
             |import scala.quoted.*
             |
             |object KeyMacro {
             |  inline def key: String = $${ keyImpl }
             |  def keyImpl(using Quotes): Expr[String] = Expr("$value")
             |}
             |""".stripMargin
        )
      os.write(
        projectPath / "frontend/src/UsesKey.scala",
        """package frontend
          |
          |object UsesKey {
          |  def key: String = common.KeyMacro.key
          |}
          |""".stripMargin
      )
      val usesKeyClass = projectPath / ".deder/out/frontend/compile/classes/frontend/UsesKey$.class"
      def expandedValue(value: String): Boolean = new String(os.read.bytes(usesKeyClass), "ISO-8859-1").contains(value)

      writeMacro("key-v1")
      executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "compile")
      assert(expandedValue("key-v1"), "Expected the first expansion in UsesKey")

      // Only the macro implementation changes: the call site and the macro's API stay the same.
      // Zinc spots it by the upstream class's compilation timestamp, which a reproducible analysis store erases.
      writeMacro("key-v2")
      executeDederCommand(projectPath, "exec", "-m", "frontend", "-t", "compile")
      assert(expandedValue("key-v2"), "Expected UsesKey to be recompiled with the new macro expansion")
      assert(!expandedValue("key-v1"), "UsesKey still contains the stale macro expansion")
    }
  }

  test("Scala.js IR of a renamed class is deleted") {
    withTestProject("sample-projects/scalajs") { projectPath =>
      val testSrcDir = projectPath / "frontend/test/src"
      val classesDir = projectPath / ".deder/out/frontend-test/compile/classes/ba/sake/deder/scalajstest"
      executeDederCommand(projectPath, "exec", "-m", "frontend-test", "-t", "compile")
      assert(os.exists(classesDir / "JsTestSuite1.sjsir"), "Expected JsTestSuite1.sjsir after the first compile")

      val renamed = os.read(testSrcDir / "JsTestSuite1.scala").replace("JsTestSuite1", "RenamedSuite")
      os.remove(testSrcDir / "JsTestSuite1.scala")
      os.write(testSrcDir / "RenamedSuite.scala", renamed)
      executeDederCommand(projectPath, "exec", "-m", "frontend-test", "-t", "compile")

      assert(os.exists(classesDir / "RenamedSuite.sjsir"), "Expected RenamedSuite.sjsir after the rename")
      // A stale .sjsir keeps the old suite reachable (reflective instantiation), so linking breaks
      // as soon as something it calls changes.
      val stale = os.list(classesDir).map(_.last).filter(_.startsWith("JsTestSuite1"))
      assert(stale.isEmpty, s"Expected no JsTestSuite1 outputs after the rename, found: ${stale.mkString(", ")}")
    }
  }
}
