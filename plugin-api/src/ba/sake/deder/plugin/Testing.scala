package ba.sake.deder.plugin

import ba.sake.tupson.JsonRW
import ba.sake.deder.plugin.internal.DataClass

/** Tests discovered in a test module, the result of [[CoreTasks.testClasses]]. Pass it to [[TaskContext.runTests]].
  *
  * Created by Deder, not by plugins.
  */
final class DiscoveredTests private[deder] (
    /** Names of the discovered test classes (suites). */
    val suiteNames: Seq[String],
    /** The discovered suites, grouped by the test framework that runs them. For tools that run test frameworks
      * themselves, through sbt's test interface.
      */
    val frameworks: Seq[DiscoveredFramework],
    // Deder's own representation of the discovered tests, read back by TaskContext.runTests
    private[deder] val underlying: AnyRef
) {
  def isEmpty: Boolean = suiteNames.isEmpty

  override def toString: String = s"DiscoveredTests(${suiteNames.mkString(", ")})"
}

/** A test framework, with the suites it runs. */
final class DiscoveredFramework private (
    /** The name the framework gives itself, e.g. `"munit"`. */
    val name: String,
    /** The class that implements `sbt.testing.Framework`, e.g. `"munit.Framework"`. */
    val className: String,
    val suites: Seq[DiscoveredSuite]
) extends DataClass {
  protected def fields: Product = (name, className, suites)

  override def toString: String = s"DiscoveredFramework($name, $className, ${suites.mkString(", ")})"
}

object DiscoveredFramework {
  def apply(name: String, className: String, suites: Seq[DiscoveredSuite]): DiscoveredFramework =
    new DiscoveredFramework(name, className, suites)
}

/** A test class or object, with the fingerprint its framework recognized it by. */
final class DiscoveredSuite private (
    /** For a Scala object, the name without the trailing `$`, as sbt's test interface expects it. */
    val className: String,
    val fingerprint: TestFingerprint
) extends DataClass {
  protected def fields: Product = (className, fingerprint)

  override def toString: String = s"DiscoveredSuite($className, $fingerprint)"
}

object DiscoveredSuite {
  def apply(className: String, fingerprint: TestFingerprint): DiscoveredSuite =
    new DiscoveredSuite(className, fingerprint)
}

/** How a framework recognizes its suites, same as `sbt.testing.Fingerprint`. */
sealed trait TestFingerprint {

  /** Whether the suites are Scala objects. */
  def isModule: Boolean
}

object TestFingerprint {

  /** Suites that extend a class or trait, same as `sbt.testing.SubclassFingerprint`. */
  final class Subclass private[TestFingerprint] (
      val superclassName: String,
      val isModule: Boolean,
      val requireNoArgConstructor: Boolean
  ) extends TestFingerprint
      with DataClass {
    protected def fields: Product = (superclassName, isModule, requireNoArgConstructor)

    override def toString: String = s"Subclass$fields"
  }

  /** Suites that have an annotation, on the class or on a method, same as `sbt.testing.AnnotatedFingerprint`. */
  final class Annotated private[TestFingerprint] (
      val annotationName: String,
      val isModule: Boolean
  ) extends TestFingerprint
      with DataClass {
    protected def fields: Product = (annotationName, isModule)

    override def toString: String = s"Annotated$fields"
  }

  def subclass(superclassName: String, isModule: Boolean, requireNoArgConstructor: Boolean): Subclass =
    new Subclass(superclassName, isModule, requireNoArgConstructor)

  def annotated(annotationName: String, isModule: Boolean): Annotated =
    new Annotated(annotationName, isModule)
}

/** What [[TaskContext.runTests]] runs, and how. */
final class TestRequest private (
    val tests: DiscoveredTests,
    val runtimeClasspath: Seq[os.Path],
    val args: Seq[String],
    val extraJvmOptions: Seq[String]
) extends DataClass {

  /** Test selectors and framework arguments, as for the `test` task, e.g. [[TaskContext.args]]. None by default, which
    * runs all the tests.
    */
  def withArgs(args: Seq[String]): TestRequest =
    new TestRequest(tests, runtimeClasspath, args, extraJvmOptions)

  /** Added after the module's `jvmOptions`, e.g. a `-javaagent`. None by default. */
  def withExtraJvmOptions(extraJvmOptions: Seq[String]): TestRequest =
    new TestRequest(tests, runtimeClasspath, args, extraJvmOptions)

  protected def fields: Product = (tests, runtimeClasspath, args, extraJvmOptions)

  override def toString: String = s"TestRequest($tests, args = $args, extraJvmOptions = $extraJvmOptions)"
}

object TestRequest {

  /** @param tests
    *   the tests to run, from [[CoreTasks.testClasses]]
    * @param runtimeClasspath
    *   e.g. [[CoreTasks.runClasspath]], or one with instrumented classes
    */
  def apply(tests: DiscoveredTests, runtimeClasspath: Seq[os.Path]): TestRequest =
    new TestRequest(tests, runtimeClasspath, Seq.empty, Seq.empty)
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
) extends DataClass {

  /** No test failed or errored. */
  def success: Boolean = failed == 0 && errors == 0

  protected def fields: Product = (total, passed, failed, errors, skipped, durationMillis, failedTestNames)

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
