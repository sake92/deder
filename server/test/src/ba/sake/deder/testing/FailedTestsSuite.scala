package ba.sake.deder.testing

import ba.sake.deder.core.ServerNotificationsLogger
import DederTestStatus.{Failure, Skipped, Success}

class FailedTestsSuite extends munit.FunSuite {

  private def results(tests: (String, DederTestStatus)*): DederTestResults =
    DederTestResults.aggregate(tests.map { (selector, status) =>
      val suite = selector.takeWhile(_ != '#')
      DederTestResult(selector, suite, selector.stripPrefix(s"$suite#"), status, 1, None)
    })

  private def update(recorded: String*)(selectors: String*)(tests: (String, DederTestStatus)*): Seq[String] =
    FailedTests.update(recorded, DederTestOptions(selectors), results(tests*), cancelled = false)

  test("a complete run replaces the recorded tests") {
    assertEquals(update("A#gone", "B#x")()("A#a" -> Success, "B#x" -> Failure), Seq("B#x"))
    assertEquals(update("A#gone")("A")("A#a" -> Success), Seq.empty)
  }

  test("running some tests keeps the others") {
    assertEquals(update("A#a", "A#b", "B#x")("A#a")("A#a" -> Success), Seq("A#b", "B#x"))
    assertEquals(update("B#x")("A%")("A#a" -> Failure), Seq("A#a", "B#x"))
    // a class that failed as a whole, e.g. in its setup, is not fixed by one of its tests
    assertEquals(update("A")("A#a")("A#a" -> Success), Seq("A"))
    assertEquals(update("A")("A")("A#a" -> Success), Seq.empty)
  }

  test("a test that didn't run stays recorded, unless it is now skipped") {
    assertEquals(update("A#renamed")("A#renamed")("A#other" -> Skipped), Seq("A#renamed"))
    assertEquals(update("A#a")("A#a")("A#a" -> Skipped), Seq.empty)
    // some frameworks report tests that are not selected as skipped
    assertEquals(update("A#a", "A#b")("A#b")("A#a" -> Skipped, "A#b" -> Success), Seq("A#a"))
  }

  test("framework arguments and cancelled runs forget only tests that ran") {
    val res = results("A#a" -> Success)
    val withArgs = DederTestOptions(Seq.empty, Seq("--exclude-tags=Slow"))
    assertEquals(FailedTests.update(Seq("A#a", "A#slow"), withArgs, res, cancelled = false), Seq("A#slow"))
    val all = DederTestOptions(Seq.empty)
    assertEquals(FailedTests.update(Seq("A#a", "B#x"), all, res, cancelled = true), Seq("B#x"))
  }

  private val outDir = FunFixture[os.Path](_ => os.temp.dir(), os.remove.all(_))

  outDir.test("--failed runs only the recorded tests") { dir =>
    var selected = Seq.empty[Seq[String]]
    def run(args: String*)(tests: (String, DederTestStatus)*): DederTestResults =
      FailedTests.run(args, dir, ServerNotificationsLogger(_ => ()), "m") { options =>
        selected = selected ++ Seq(options.testSelectors)
        results(tests*)
      }

    run("--failed")("A#a" -> Failure, "A#issue #2" -> Failure, "B#b" -> Success) // never ran: all tests
    run("--failed", "A#a")("A#a" -> Success)
    val notFound = run("--failed")("A#a" -> Skipped)
    run("--failed")("A#issue #2" -> Success)
    assertEquals(selected, Seq(Seq.empty, Seq("A#a"), Seq("A#issue #2"), Seq("A#issue #2")))
    assertEquals((notFound.success, notFound.notRerun), (false, Seq("A#issue #2")))

    val nothingLeft = run("--failed")()
    assertEquals((nothingLeft.success, nothingLeft.total, selected.size), (true, 0, 4))
  }

  outDir.test("a run that fails without knowing which tests keeps the record") { dir =>
    def run(args: String*)(res: DederTestResults): DederTestResults =
      FailedTests.run(args, dir, ServerNotificationsLogger(_ => ()), "m")(_ => res)
    run()(results("A#a" -> Failure))
    run()(DederTestResults.empty.copy(errors = 1))
    assertEquals(run("--failed")(results("A#a" -> Failure)).total, 1)
  }
}
