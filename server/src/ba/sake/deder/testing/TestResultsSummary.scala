package ba.sake.deder.testing

import java.time.Duration
import ba.sake.deder.core.{
  ModuleFailure,
  ServerNotification,
  ServerNotificationsLogger,
  PlainTextWritable,
  Summarizable
}
import ba.sake.deder.toPrettyString
import ba.sake.tupson.JsonRW

case class TestResultsSummary(
    success: Boolean,
    suitesTotal: Int,
    suitesFailed: Int,
    suitesPassed: Int,
    testsTotal: Int,
    testsFailed: Int,
    testsErrors: Int,
    testsSkipped: Int,
    testsPassed: Int,
    /** Sum of all suites, which can run in parallel. */
    duration: Long,
    /** How long the whole request took. */
    totalDurationMillis: Long,
    modules: Map[String, DederTestResults],
    rerunPlans: Seq[TestRerunPlan] = Seq.empty,
    failures: Seq[ModuleFailure] = Seq.empty,
    /** Explicitly given selectors that matched no test in any module (makes the run fail). */
    unmatchedSelectors: Seq[String] = Seq.empty
) derives JsonRW

case class TestRerunPlan(
    moduleId: String,
    selectors: Seq[String]
) derives JsonRW

object TestResultsSummary {

  given PlainTextWritable[TestResultsSummary] with {
    def write(summary: TestResultsSummary): String = {
      val noTestsFound = summary.modules.values.exists(_.noTestsFound)
      val nothingToRun = summary.modules.nonEmpty && summary.modules.values.forall(_.hasNoTests)
      val statusIcon =
        if summary.success && summary.testsTotal == 0 && (noTestsFound || nothingToRun) then "⚠️  NO TESTS FOUND"
        else if summary.success then "✅ PASSED"
        else if summary.failures.exists(_.cancelled) then "🚫 CANCELLED"
        else "🔴 FAILED"
      val suitesStr = renderCounts(passed = summary.suitesPassed, failed = summary.suitesFailed)
      val testsStr = renderCounts(
        passed = summary.testsPassed,
        failed = summary.testsFailed,
        errors = summary.testsErrors,
        skipped = summary.testsSkipped
      )
      val timeStr = Duration.ofMillis(summary.totalDurationMillis).toPrettyString
      val summaryLine = s"$statusIcon  Suites: $suitesStr  │  Tests: $testsStr  │  $timeStr"
      val separator = "═" * summaryLine.length
      // render successful modules first, then failed
      val successfulModules =
        summary.modules.filter { case (_, res) => res.success }.toSeq.sortBy(_._1)
      val successfulModulesSummary =
        if summary.unmatchedSelectors.nonEmpty then s"  🔴 No tests matched selector(s): ${summary.unmatchedSelectors.mkString(", ")}"
        else successfulModules
            .map { case (moduleId, res) =>
              if res.noTestsFound then s"  ⚠️  NO TESTS FOUND $moduleId"
              else if res.hasNoTests then s"  ➖ NO TESTS $moduleId"
              else s"  ✅ PASSED $moduleId"
            }
            .mkString("\n")
      val failedModules = summary.modules.filter { case (_, res) => !res.success }.toSeq.sortBy(_._1)
      val failedModulesSummary = failedModules
        .map { case (moduleId, res) =>
          val rerunPlan = summary.rerunPlans.find(_.moduleId == moduleId)
          val selectors = rerunPlan.map(_.selectors).getOrElse(res.failedTestNames)
          val failedTestsSummary = renderTests(selectors, "       ")
          val counts = renderFailureCounts(res.failed, res.errors, res.notRerun.size)
          val notRerunSummary =
            if res.notRerun.isEmpty then ""
            else
              "       Failed before, but not found now (renamed or removed?). Run all tests to forget them:\n" +
                renderTests(res.notRerun, "         ")
          val rerunSummary = rerunPlan
            .map(plan => s"       Re-run:\n         ${renderRerunCommand(plan)}")
            .getOrElse("")
          Seq(s"  🔴 FAILED $moduleId ($counts)", failedTestsSummary, rerunSummary, notRerunSummary)
            .filter(_.trim.nonEmpty)
            .mkString("\n")
        }
        .mkString("\n")

      val (skippedModuleFailures, failedModuleFailures) = summary.failures.partition(_.causedBy.isDefined)
      val failedModuleFailuresSummary = failedModuleFailures.sortBy(_.moduleId)
        .map(f => if f.cancelled then s"  🚫 CANCELLED ${f.moduleId}" else s"  🔴 FAILED ${f.moduleId} (${f.error})")
        .mkString("\n")
      val skippedModuleFailuresSummary = skippedModuleFailures.sortBy(_.moduleId)
        .map { f =>
          s"  ⏭️  SKIPPED ${f.moduleId} (${f.causedBy.get} ${if f.cancelled then "was cancelled" else "failed"})"
        }
        .mkString("\n")

      val noTestsFoundHint =
        if noTestsFound then
          "  ⚠️  Modules with NO TESTS FOUND have test classes, but none is a test. If that's not expected, check their `deps` and `testFrameworks`."
        else if summary.success && nothingToRun then
          "  ⚠️  There are no test classes. If that's not expected, check `root` and `sources` of the test modules."
        else ""

      Seq(
        separator,
        summaryLine,
        successfulModulesSummary,
        noTestsFoundHint,
        failedModulesSummary,
        failedModuleFailuresSummary,
        skippedModuleFailuresSummary,
        separator
      ).filter(_.trim.nonEmpty).mkString("\n")
    }
  }

  private val MaxListedTests = 20
  private val MaxRerunSelectors = 5

  private def renderTests(selectors: Seq[String], indent: String): String = {
    val more = selectors.size - MaxListedTests
    (selectors.take(MaxListedTests).map(s => s"$indent- ${DederTestNames.forConsole(s)}") ++
      Option.when(more > 0)(s"$indent... and $more more")).mkString("\n")
  }

  /** Most important first, without zeros, e.g. "2 failed, 1 skipped, 3 passed". */
  private def renderCounts(passed: Int, failed: Int, errors: Int = 0, skipped: Int = 0): String = {
    val parts = Seq(
      Option.when(failed > 0)(s"$failed failed"),
      Option.when(errors > 0)(s"$errors errored"),
      Option.when(skipped > 0)(s"$skipped skipped"),
      Option.when(passed > 0)(s"$passed passed")
    ).flatten
    if parts.isEmpty then "0 passed" else parts.mkString(", ")
  }

  private def renderFailureCounts(failed: Int, errors: Int, notRerun: Int): String = {
    val failurePart = Option.when(failed > 0)(s"$failed failed")
    val errorPart = Option.when(errors > 0)(s"$errors errored")
    val notRerunPart = Option.when(notRerun > 0)(s"$notRerun not found")
    Seq(failurePart, errorPart, notRerunPart).flatten.mkString(", ")
  }

  private def renderRerunCommand(plan: TestRerunPlan): String = {
    val tests = if plan.selectors.size > MaxRerunSelectors then Seq(FailedTests.Flag) else plan.selectors
    val commandParts = Seq("deder", "exec", "-t", "test", "-m", plan.moduleId) ++ tests
    val quotedParts = commandParts.map(shellQuote)
    quotedParts.mkString(" ")
  }

  private def shellQuote(value: String): String = {
    val safeCharacters = value.nonEmpty && value.forall { char =>
      char.isLetterOrDigit || "-_./:#%+".contains(char)
    }
    if safeCharacters then value
    else {
      val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("`", "\\`")
      s"\"$escaped\""
    }
  }

  private def rerunPlan(moduleId: String, results: DederTestResults): Option[TestRerunPlan] = {
    val selectors = failedSelectors(results)
    Option.when(selectors.nonEmpty)(TestRerunPlan(moduleId, selectors))
  }

  /** Selectors that run only the tests that failed. */
  private[testing] def failedSelectors(results: DederTestResults): Seq[String] =
    selectors(results, status => status == DederTestStatus.Failure || status == DederTestStatus.Error)

  private[testing] def selectors(results: DederTestResults, include: DederTestStatus => Boolean): Seq[String] =
    results.suites
      .flatMap(suite => suite.testCases.filter(t => include(t.status)).map(t => renderSelector(suite.name, t.name)))
      .distinct
      .sorted

  private def renderSelector(suiteName: String, testCaseName: String): String = {
    val suitePrefix = s"$suiteName."
    val selectorPrefix = s"$suiteName#"
    if testCaseName == suiteName then suiteName
    else if testCaseName.startsWith(selectorPrefix) then testCaseName
    else if testCaseName.startsWith(suitePrefix) then
      val relativeTestName = testCaseName.stripPrefix(suitePrefix)
      s"$suiteName#$relativeTestName"
    else s"$suiteName#$testCaseName"
  }

  given Summarizable[DederTestResults, TestResultsSummary] with
    def summarize(resultsMap: Seq[(String, DederTestResults)], failures: Seq[ModuleFailure], totalDuration: java.time.Duration): TestResultsSummary = {
      val allResults = resultsMap.map(_._2)
      // a selector usually matches in only some modules, so fail only when nothing ran in any module
      val unmatchedSelectors =
        if allResults.nonEmpty && allResults.forall(_.unmatchedSelectors.nonEmpty) then
          allResults.flatMap(_.unmatchedSelectors).distinct
        else Seq.empty
      val rerunPlans = resultsMap.flatMap((moduleId, results) => rerunPlan(moduleId, results)).sortBy(_.moduleId)
      TestResultsSummary(
        success = allResults.forall(_.success) && failures.isEmpty && unmatchedSelectors.isEmpty,
        suitesTotal = allResults.map(_.suitesTotal).sum,
        suitesFailed = allResults.map(_.suitesFailed).sum,
        suitesPassed = allResults.map(_.suitesPassed).sum,
        testsTotal = allResults.map(_.total).sum,
        testsFailed = allResults.map(_.failed).sum,
        testsErrors = allResults.map(_.errors).sum,
        testsSkipped = allResults.map(_.skipped).sum,
        testsPassed = allResults.map(_.passed).sum,
        duration = allResults.map(_.duration).sum,
        totalDurationMillis = totalDuration.toMillis(),
        modules = resultsMap.toMap,
        rerunPlans = rerunPlans,
        failures = failures,
        unmatchedSelectors = unmatchedSelectors
      )
    }

}
