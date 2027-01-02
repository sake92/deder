package ba.sake.deder.testing

import java.time.Duration
import ba.sake.deder.core.{ModuleFailure, PlainTextWritable, Summarizable}

class TestResultsSummarySuite extends munit.FunSuite {

  test("includes skipped modules in a failed cross-module test summary") {
    val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq("passing" -> DederTestResults.empty),
      failures = Seq(ModuleFailure("native", "native", Some("native"))),
      totalDuration = Duration.ofSeconds(1)
    )

    assert(!summary.success)
    assertEquals(summary.failures.map(_.moduleId), Seq("native"))
    val output = summon[PlainTextWritable[TestResultsSummary]].write(summary)
    assert(output.contains("🔴 FAILED"))
    assert(output.contains("✅ PASSED passing"))
    assert(output.contains("⏭️  SKIPPED native (native failed)"))
  }

  test("reports errors separately and emits fully qualified rerun plans") {
    val testCases = Seq(
      DederTestCaseReport(
        name = "returns value",
        classname = "example.MySuite",
        status = DederTestStatus.Failure,
        duration = 10L
      ),
      DederTestCaseReport(
        name = "example.MySuite.throws unexpectedly",
        classname = "example.MySuite",
        status = DederTestStatus.Error,
        duration = 20L
      ),
      DederTestCaseReport(
        name = "passes",
        classname = "example.MySuite",
        status = DederTestStatus.Success,
        duration = 5L
      )
    )
    val results = DederTestResults(
      total = testCases.size,
      passed = 1,
      failed = 1,
      errors = 1,
      skipped = 0,
      duration = testCases.map(_.duration).sum,
      suites = Seq(
        DederTestSuiteReport(
          name = "example.MySuite",
          testCases = testCases,
          duration = testCases.map(_.duration).sum
        )
      )
    )
    val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq("app-test" -> results),
      failures = Seq.empty,
      totalDuration = Duration.ofSeconds(2)
    )

    assertEquals(summary.testsFailed, 1)
    assertEquals(summary.testsErrors, 1)
    assertEquals(
      summary.rerunPlans,
      Seq(
        TestRerunPlan(
          moduleId = "app-test",
          selectors = Seq(
            "example.MySuite#returns value",
            "example.MySuite#throws unexpectedly"
          )
        )
      )
    )

    val output = summon[PlainTextWritable[TestResultsSummary]].write(summary)
    assert(output.contains("1 failed, 1 errored"))
    assert(output.contains("example.MySuite#returns value"))
    assert(output.contains("example.MySuite#throws unexpectedly"))
    assert(output.contains("""deder exec -t test -m app-test "example.MySuite#returns value" "example.MySuite#throws unexpectedly""""))
  }

  private def write(modules: (String, DederTestResults)*): String =
    summon[PlainTextWritable[TestResultsSummary]].write(
      summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(modules, Seq.empty, Duration.ofSeconds(1))
    )

  test("lists only the first failures, and reruns many of them with --failed") {
    def failed(count: Int) = {
      val cases = (1 to count).map(i => DederTestCaseReport(f"test$i%03d", "MySuite", DederTestStatus.Failure, 1L))
      DederTestResults(count, 0, count, 0, 0, 1L, suites = Seq(DederTestSuiteReport("MySuite", cases, 1L)))
    }
    val few = write("app-test" -> failed(5))
    assert(few.contains("-m app-test MySuite#test001 MySuite#test002 MySuite#test003 MySuite#test004 MySuite#test005"), few)
    val many = write("app-test" -> failed(100))
    assertEquals(many.linesIterator.count(_.contains("- MySuite#")), 20, many)
    assert(many.contains("... and 80 more"), many)
    assert(many.contains("deder exec -t test -m app-test --failed\n"), many)
  }

  test("a run without any tests doesn't look like a passed one") {
    val noTests = DederTestResults.empty.copy(hasNoTests = true)
    val passed = DederTestResults(total = 1, passed = 1, failed = 0, errors = 0, skipped = 0, duration = 1L)
    val onlyEmpty = write("app-test" -> noTests)
    assert(onlyEmpty.contains("⚠️  NO TESTS FOUND  Suites"), onlyEmpty)
    assert(onlyEmpty.contains("There are no test classes."), onlyEmpty)
    val mixed = write("app-test" -> noTests, "lib-test" -> passed)
    assert(mixed.contains("✅ PASSED  Suites"), mixed)
    assert(mixed.contains("➖ NO TESTS app-test"), mixed)
    assert(!mixed.contains("There are no test classes."), mixed)
  }

  test("lists failures first and leaves out zero counts") {
    def summaryLine(results: DederTestResults): String = {
      val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
        resultsMap = Seq("app-test" -> results),
        failures = Seq.empty,
        totalDuration = Duration.ofSeconds(1)
      )
      summon[PlainTextWritable[TestResultsSummary]].write(summary).linesIterator.find(_.contains("Tests:")).get
    }

    val mixed = summaryLine(DederTestResults(total = 7, passed = 3, failed = 2, errors = 1, skipped = 1, duration = 5))
    assert(mixed.contains("Tests: 2 failed, 1 errored, 1 skipped, 3 passed  │"), mixed)

    val passing = summaryLine(DederTestResults(total = 3, passed = 3, failed = 0, errors = 0, skipped = 0, duration = 5))
    // the time of the whole run, not the sum of the suites
    assert(passing.contains("Tests: 3 passed  │  1.00s"), passing)

    val empty = summaryLine(DederTestResults.empty)
    assert(empty.contains("Suites: 0 passed  │  Tests: 0 passed  │"), empty)
  }

  test("uses the suite name for suite-level failures and omits reruns on success") {
    val suiteName = "example.SuiteLevelFailure"
    val failedResults = DederTestResults(
      total = 1,
      passed = 0,
      failed = 1,
      errors = 0,
      skipped = 0,
      duration = 1L,
      suites = Seq(
        DederTestSuiteReport(
          name = suiteName,
          testCases = Seq(
            DederTestCaseReport(
              name = suiteName,
              classname = suiteName,
              status = DederTestStatus.Failure,
              duration = 1L
            )
          ),
          duration = 1L
        )
      )
    )
    val failingSummary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq("app-test" -> failedResults),
      failures = Seq.empty,
      totalDuration = Duration.ofSeconds(1)
    )
    assertEquals(failingSummary.rerunPlans.map(_.selectors), Seq(Seq(suiteName)))

    val passingSummary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq("app-test" -> DederTestResults.empty),
      failures = Seq.empty,
      totalDuration = Duration.ofSeconds(1)
    )
    assertEquals(passingSummary.rerunPlans, Seq.empty)
    assert(!summon[PlainTextWritable[TestResultsSummary]].write(passingSummary).contains("Re-run:"))
  }

  test("withUnmatchedSelectors marks results only when selectors were given and no test ran") {
    val nothingRan = DederTestResults(total = 1, passed = 0, failed = 0, errors = 0, skipped = 1, duration = 0)
    assertEquals(nothingRan.withUnmatchedSelectors(Seq("Foo#nope")).unmatchedSelectors, Seq("Foo#nope"))
    assertEquals(nothingRan.withUnmatchedSelectors(Seq.empty).unmatchedSelectors, Seq.empty)
    val oneRan = DederTestResults(total = 1, passed = 1, failed = 0, errors = 0, skipped = 0, duration = 0)
    assertEquals(oneRan.withUnmatchedSelectors(Seq("Foo")).unmatchedSelectors, Seq.empty)
  }

  test("fails when selectors matched no test in any module") {
    val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq(
        "a-test" -> DederTestResults.empty.withUnmatchedSelectors(Seq("nope.Suite")),
        "b-test" -> DederTestResults.empty.withUnmatchedSelectors(Seq("nope.Suite"))
      ),
      failures = Seq.empty,
      totalDuration = Duration.ofSeconds(1)
    )
    assert(!summary.success)
    assertEquals(summary.unmatchedSelectors, Seq("nope.Suite"))
    val output = summon[PlainTextWritable[TestResultsSummary]].write(summary)
    assert(output.contains("🔴 FAILED"), output)
    assert(output.contains("No tests matched selector(s): nope.Suite"), output)
    assert(!output.contains("✅ PASSED a-test"), output)
  }

  test("shows modules with test classes but no tests") {
    def output(results: (String, DederTestResults)*) = {
      val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(results, Seq.empty, Duration.ofSeconds(1))
      assert(summary.success)
      summon[PlainTextWritable[TestResultsSummary]].write(summary)
    }
    val ran = DederTestResults(total = 1, passed = 1, failed = 0, errors = 0, skipped = 0, duration = 5)
    val noTests = DederTestResults.empty.copy(noTestsFound = true)

    val some = output("a-test" -> ran, "b-test" -> noTests, "c-test" -> DederTestResults.empty)
    assert(some.contains("✅ PASSED  Suites"), some)
    assert(some.contains("NO TESTS FOUND b-test"), some)
    assert(some.contains("✅ PASSED c-test"), some)
    // nothing ran at all
    val none = output("b-test" -> noTests)
    assert(!none.contains("PASSED"), none)
  }

  test("passes when selectors matched tests in at least one module") {
    val ran = DederTestResults(total = 1, passed = 1, failed = 0, errors = 0, skipped = 0, duration = 5)
    val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq(
        "a-test" -> DederTestResults.empty.withUnmatchedSelectors(Seq("b.MySuite")),
        "b-test" -> ran.withUnmatchedSelectors(Seq("b.MySuite"))
      ),
      failures = Seq.empty,
      totalDuration = Duration.ofSeconds(1)
    )
    assert(summary.success)
    assertEquals(summary.unmatchedSelectors, Seq.empty)
  }

  test("a cancelled test run is reported as cancelled") {
    val summary = summon[Summarizable[DederTestResults, TestResultsSummary]].summarize(
      resultsMap = Seq.empty,
      failures = Seq(
        ModuleFailure("core-test", "Task 'test' on module 'core-test' was cancelled", None, cancelled = true),
        ModuleFailure("app-test", "skipped", Some("app"), cancelled = true)
      ),
      totalDuration = Duration.ofSeconds(1)
    )
    assert(!summary.success)
    val output = summon[PlainTextWritable[TestResultsSummary]].write(summary)
    assert(output.contains("🚫 CANCELLED  Suites:"), output)
    assert(output.contains("  🚫 CANCELLED core-test"), output)
    assert(output.contains("⏭️  SKIPPED app-test (app was cancelled)"), output)
    assert(!output.contains("FAILED"), output)
  }
}
