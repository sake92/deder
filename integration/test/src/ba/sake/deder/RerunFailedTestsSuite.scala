package ba.sake.deder

class RerunFailedTestsSuite extends BaseIntegrationSuite {

  test("--failed runs only the tests that failed before") {
    withTestProject("sample-projects/tests") { project =>
      def writeSuites(fixed: Boolean): Unit = {
        os.write.over(project / "munit/src/munittest/MunitSuite.scala", s"""package munittest
          |class MunitSuite extends munit.FunSuite {
          |  test("passes") {}
          |  test("issue #1") { assert($fixed) }
          |  test("fails") { assert($fixed) }
          |}
          |""".stripMargin)
        // utest can't select tests, so it runs the whole suite, once
        os.write.over(project / "utest/src/utesttest/UtestSuite.scala", s"""package utesttest
          |import utest.*
          |object UtestSuite extends TestSuite {
          |  val tests = Tests {
          |    test("one") { assert($fixed) }
          |    test("two") { assert($fixed) }
          |  }
          |}
          |""".stripMargin)
      }
      def run(args: String*): (Int, String) = {
        val command = Seq("exec", "--no-color", "-t", "test", "-m", "munit", "-m", "utest") ++ args
        val res = executeDederCommand(project, command*)
        (res.exitCode, res.out.text() + res.err.text())
      }

      writeSuites(fixed = false)
      val (allExit, allOut) = run()
      assertEquals(allExit, 1, allOut)
      assert(allOut.contains("Tests: 4 failed, 1 passed"), allOut)

      val (failedExit, failedOut) = run("--failed")
      assertEquals(failedExit, 1, failedOut)
      assert(failedOut.contains("Tests: 4 failed"), failedOut)
      assert(!failedOut.contains("1 passed"), failedOut)

      writeSuites(fixed = true)
      val (fixedExit, fixedOut) = run("--failed")
      assertEquals(fixedExit, 0, fixedOut)
      assert(fixedOut.contains("4 passed"), fixedOut)

      val (noneExit, noneOut) = run("--failed")
      assertEquals(noneExit, 0, noneOut)
      assert(noneOut.contains("No failed tests to rerun"), noneOut)
    }
  }
}
