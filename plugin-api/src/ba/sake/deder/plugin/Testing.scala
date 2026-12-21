package ba.sake.deder.plugin

import ba.sake.tupson.JsonRW

/** Tests discovered in a test module, the result of [[CoreTasks.testClasses]]. Pass it to [[TaskContext.runTests]].
  *
  * Created by Deder, not by plugins.
  */
final class DiscoveredTests private[deder] (
    /** Names of the discovered test classes (suites). */
    val suiteNames: Seq[String],
    // Deder's own representation of the discovered tests, read back by TaskContext.runTests
    private[deder] val underlying: AnyRef
) {
  def isEmpty: Boolean = suiteNames.isEmpty

  override def toString: String = s"DiscoveredTests(${suiteNames.mkString(", ")})"
}

/** Results of [[TaskContext.runTests]]. */
final class TestResults private (
    val total: Int,
    val passed: Int,
    val failed: Int,
    val errors: Int,
    val skipped: Int,
    val durationMillis: Long,
    val failedTestNames: Seq[String]
) {

  /** No test failed or errored. */
  def success: Boolean = failed == 0 && errors == 0

  override def equals(other: Any): Boolean = other match {
    case that: TestResults =>
      total == that.total && passed == that.passed && failed == that.failed && errors == that.errors &&
      skipped == that.skipped && durationMillis == that.durationMillis && failedTestNames == that.failedTestNames
    case _ => false
  }

  override def hashCode(): Int = (total, passed, failed, errors, skipped, durationMillis, failedTestNames).##

  override def toString: String =
    s"TestResults(total = $total, passed = $passed, failed = $failed, errors = $errors, skipped = $skipped)"
}

object TestResults {
  def apply(
      total: Int,
      passed: Int,
      failed: Int,
      errors: Int,
      skipped: Int,
      durationMillis: Long,
      failedTestNames: Seq[String]
  ): TestResults = new TestResults(total, passed, failed, errors, skipped, durationMillis, failedTestNames)

  // JSON shape of TestResults (stored in task results). Private, so it is not part of the binary API.
  private final case class TestResultsJson(
      total: Int,
      passed: Int,
      failed: Int,
      errors: Int,
      skipped: Int,
      durationMillis: Long,
      failedTestNames: Seq[String]
  ) derives JsonRW

  given testResultsJsonRW: JsonRW[TestResults] =
    JsonRW[TestResultsJson].bimap(j =>
      TestResults(j.total, j.passed, j.failed, j.errors, j.skipped, j.durationMillis, j.failedTestNames)
    )(r => TestResultsJson(r.total, r.passed, r.failed, r.errors, r.skipped, r.durationMillis, r.failedTestNames))
}
