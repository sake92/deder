package ba.sake.deder.testing

import sbt.testing.Status
import ba.sake.tupson.JsonRW
import java.io.{PrintWriter, StringWriter}

case class DederTestOptions(
    testSelectors: Seq[String],
    frameworkArgs: Seq[String] = Seq.empty
)

object DederTestOptions {
  /** Separates Deder's suite/test selectors from arguments passed unchanged to each test framework. */
  def fromArgs(args: Seq[String]): DederTestOptions = {
    val (testSelectors, separatorAndFrameworkArgs) = args.span(_ != "--")
    val frameworkArgs = separatorAndFrameworkArgs.drop(1)
    DederTestOptions(testSelectors, frameworkArgs)
  }
}

enum DederTestStatus derives JsonRW {
  case Success, Failure, Error, Skipped
}

object DederTestStatus {
  def fromSbt(status: Status): DederTestStatus = status match {
    case Status.Success  => DederTestStatus.Success
    case Status.Failure  => DederTestStatus.Failure
    case Status.Error    => DederTestStatus.Error
    case Status.Skipped  => DederTestStatus.Skipped
    case Status.Ignored  => DederTestStatus.Skipped
    case Status.Canceled => DederTestStatus.Skipped
    case Status.Pending  => DederTestStatus.Skipped
  }
}

object DederTestNames {
  def normalizeSuiteName(name: String): String = name.stripSuffix("$")

  private val MaxConsoleLength = 200

  /** Shortens a name for the console: names of parameterized and dynamic tests contain their arguments, which can be
    * huge. The suite in `suite#test` is always kept. Reports and selectors need the full name.
    */
  def forConsole(name: String): String = {
    val end = name.indexOf('#') + 1 + MaxConsoleLength
    if name.length <= end then name
    else name.substring(0, if Character.isHighSurrogate(name.charAt(end - 1)) then end - 1 else end) + "…"
  }

  /** Replaces halves of surrogate pairs with U+FFFD: they can't be written as UTF-8, so not in the results' JSON. They
    * get into test names and messages through the arguments of parameterized tests.
    */
  def withoutLoneSurrogates(text: String): String =
    if !text.exists(_.isSurrogate) then text
    else
      text.codePoints().toArray.foldLeft(new java.lang.StringBuilder(text.length)) { (sb, cp) =>
        sb.appendCodePoint(if cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE then 0xfffd else cp)
      }.toString
}

case class DederTestFailure(
    message: Option[String],
    stackTrace: Option[String]
) derives JsonRW

object DederTestFailure {
  def fromThrowable(t: Throwable): DederTestFailure = {
    val writer = new StringWriter()
    val printer = new PrintWriter(writer)
    try t.printStackTrace(printer)
    finally printer.close()
    DederTestFailure(
      message = Option(t.getMessage).map(DederTestNames.withoutLoneSurrogates),
      stackTrace = Option(writer.toString).filter(_.nonEmpty).map(DederTestNames.withoutLoneSurrogates)
    )
  }
}

case class DederTestCaseReport(
    name: String,
    classname: String,
    status: DederTestStatus,
    duration: Long,
    failure: Option[DederTestFailure] = None
) derives JsonRW

case class DederTestSuiteReport(
    name: String,
    testCases: Seq[DederTestCaseReport],
    duration: Long,
    systemOut: Option[String] = None,
    systemErr: Option[String] = None
) derives JsonRW {
  def total: Int = testCases.size
  def passed: Int = testCases.count(_.status == DederTestStatus.Success)
  def failed: Int = testCases.count(_.status == DederTestStatus.Failure)
  def errors: Int = testCases.count(_.status == DederTestStatus.Error)
  def skipped: Int = testCases.count(_.status == DederTestStatus.Skipped)
}

case class DederTestResult(
    name: String,
    suiteName: String,
    testCaseName: String,
    status: DederTestStatus,
    duration: Long,
    failure: Option[DederTestFailure]
)

case class DederTestResults(
    total: Int,
    passed: Int,
    failed: Int,
    errors: Int,
    skipped: Int,
    duration: Long,
    failedTestNames: Seq[String] = Seq.empty,
    suites: Seq[DederTestSuiteReport] = Seq.empty,
    /** Selectors given explicitly for which no test ran in this module (empty when no selectors were given). */
    unmatchedSelectors: Seq[String] = Seq.empty,
    /** Tests that failed before and should have been rerun, but did not run (e.g. they were renamed). */
    notRerun: Seq[String] = Seq.empty,
    /** The module has test classes, but none of them is a test, e.g. because of a missing test framework. */
    noTestsFound: Boolean = false,
    /** All tests were asked for, but the module has none. That is normal for a module, but not for the whole run. */
    hasNoTests: Boolean = false
) derives JsonRW {
  def success: Boolean = failed == 0 && errors == 0 && notRerun.isEmpty

  /** Records `testSelectors` as unmatched when they were given but no test actually ran (passed, failed or errored). */
  def withUnmatchedSelectors(testSelectors: Seq[String]): DederTestResults =
    if testSelectors.nonEmpty && passed + failed + errors == 0 then copy(unmatchedSelectors = testSelectors) else this

  /** Total number of test suites executed. */
  def suitesTotal: Int = suites.size
  /** Number of suites where no test case failed or errored. */
  def suitesPassed: Int = suites.count(s => s.failed == 0 && s.errors == 0)
  /** Number of suites where at least one test case failed or errored. */
  def suitesFailed: Int = suites.count(s => s.failed > 0 || s.errors > 0)

  def withSuiteStdout(outputs: Map[String, String]): DederTestResults =
    copy(
      suites = suites.map { suite =>
        suite.copy(systemOut = outputs.get(suite.name).filter(_.nonEmpty).orElse(suite.systemOut))
      }
    )
}

object DederTestResults {
  def empty: DederTestResults = DederTestResults(0, 0, 0, 0, 0, 0)

  def aggregate(results: Seq[DederTestResult]): DederTestResults = {
    val failedOrError = results.filter(r =>
      r.status == DederTestStatus.Failure || r.status == DederTestStatus.Error
    )
    val suites = results
      .groupBy(_.suiteName)
      .toSeq
      .sortBy(_._1)
      .map { case (suiteName, suiteResults) =>
        DederTestSuiteReport(
          name = suiteName,
          testCases = suiteResults
            .sortBy(_.testCaseName)
            .map { res =>
              DederTestCaseReport(
                name = res.testCaseName,
                classname = suiteName,
                status = res.status,
                duration = res.duration,
                failure = res.failure
              )
            },
          duration = suiteResults.map(_.duration).sum
        )
      }
    DederTestResults(
      total = results.size,
      passed = results.count(_.status == DederTestStatus.Success),
      failed = results.count(_.status == DederTestStatus.Failure),
      errors = results.count(_.status == DederTestStatus.Error),
      skipped = results.count(_.status == DederTestStatus.Skipped),
      duration = results.map(_.duration).sum,
      failedTestNames = failedOrError.map(_.name),
      suites = suites
    )
  }
}
