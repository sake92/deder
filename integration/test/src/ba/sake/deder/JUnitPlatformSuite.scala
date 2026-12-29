package ba.sake.deder

/** All JUnit 5+ classes of a test JVM run in one JUnit Platform launch. */
class JUnitPlatformSuite extends BaseIntegrationSuite {

  for (junit, jupiterInterface) <- Seq("5.10.1" -> "0.16.0", "6.1.3" -> "0.20.0") do
    test(s"JUnit $junit classes share one launch") {
      withTestProject("sample-projects/tests") { project =>
        os.write.over(project / "deder.pkl", s"""amends "../../config/resources/ba/sake/deder/config/DederProject.pkl"
          |modules {
          |  new JavaTestModule {
          |    id = "junit"
          |    maxTestForks = 1
          |    testParallelism = 4
          |    deps {
          |      "com.github.sbt.junit:jupiter-interface:$jupiterInterface"
          |      "org.junit.jupiter:junit-jupiter:$junit"
          |    }
          |  }
          |}
          |""".stripMargin)
        def write(name: String, content: String): Unit =
          os.write(project / "junit/src/t" / s"$name.java", s"package t;\nimport org.junit.jupiter.api.*;\n$content", createFolders = true)
        write("Busy", """
          |class Busy {
          |  static final java.util.concurrent.atomic.AtomicInteger running = new java.util.concurrent.atomic.AtomicInteger();
          |  static final java.util.concurrent.CountDownLatch two = new java.util.concurrent.CountDownLatch(2);
          |}""".stripMargin)
        // each needs the other one to run at the same time
        for name <- Seq("OneTest", "TwoTest") do
          write(name, s"""
            |class $name {
            |  @Test void parallel() throws Exception {
            |    Busy.running.incrementAndGet();
            |    Busy.two.countDown();
            |    Assertions.assertTrue(Busy.two.await(20, java.util.concurrent.TimeUnit.SECONDS));
            |    Thread.sleep(500);
            |    Busy.running.decrementAndGet();
            |  }
            |}""".stripMargin)
        write("AloneTest", """
          |@org.junit.jupiter.api.parallel.Isolated
          |class AloneTest {
          |  @Test void nothingElseRuns() throws Exception {
          |    for (int i = 0; i < 20; i++) { Assertions.assertEquals(0, Busy.running.get()); Thread.sleep(50); }
          |  }
          |}""".stripMargin)
        write("MethodsTest", """
          |class MethodsTest {
          |  @Test void works() {}
          |  @Test @Tag("slow") void fails() { throw new AssertionError("on purpose"); }
          |  @Nested class Inner { @Test void nested() {} }
          |}""".stripMargin)

        def run(args: String*): (Int, String) = {
          val res = executeDederCommand(project, Seq("exec", "--no-color", "-t", "test") ++ args*)
          (res.exitCode, res.out.text() + res.err.text())
        }
        val (parallelExit, parallelOut) = run("t.OneTest", "t.TwoTest", "t.AloneTest")
        assertEquals(parallelExit, 0, parallelOut)
        assert(parallelOut.contains("Tests: 3 passed"), parallelOut)

        val (allExit, allOut) = run("t.MethodsTest")
        assertEquals(allExit, 1, allOut)
        assert(allOut.contains("Tests: 1 failed, 2 passed"), allOut)
        assert(allOut.contains("t.MethodsTest#fails()"), allOut)

        // the command suggested for rerunning a failed test
        val (failedExit, failedOut) = run("t.MethodsTest#fails()")
        assertEquals(failedExit, 1, failedOut)
        assert(failedOut.contains("Tests: 1 failed  "), failedOut)

        val (tagExit, tagOut) = run("t.MethodsTest", "--", "--exclude-tags=slow")
        assertEquals(tagExit, 0, tagOut)
        assert(tagOut.contains("Tests: 2 passed"), tagOut)
      }
    }
}
