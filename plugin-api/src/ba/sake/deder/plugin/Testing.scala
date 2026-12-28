package ba.sake.deder.plugin

import ba.sake.tupson.JsonRW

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
) {
  override def equals(other: Any): Boolean = other match {
    case that: DiscoveredFramework => name == that.name && className == that.className && suites == that.suites
    case _                         => false
  }

  override def hashCode(): Int = (name, className, suites).##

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
) {
  override def equals(other: Any): Boolean = other match {
    case that: DiscoveredSuite => className == that.className && fingerprint == that.fingerprint
    case _                     => false
  }

  override def hashCode(): Int = (className, fingerprint).##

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
  ) extends TestFingerprint {
    private def fields = (superclassName, isModule, requireNoArgConstructor)

    override def equals(other: Any): Boolean = other match {
      case that: Subclass => fields == that.fields
      case _              => false
    }

    override def hashCode(): Int = fields.##

    override def toString: String = s"Subclass$fields"
  }

  /** Suites that have an annotation, on the class or on a method, same as `sbt.testing.AnnotatedFingerprint`. */
  final class Annotated private[TestFingerprint] (
      val annotationName: String,
      val isModule: Boolean
  ) extends TestFingerprint {
    private def fields = (annotationName, isModule)

    override def equals(other: Any): Boolean = other match {
      case that: Annotated => fields == that.fields
      case _               => false
    }

    override def hashCode(): Int = fields.##

    override def toString: String = s"Annotated$fields"
  }

  def subclass(superclassName: String, isModule: Boolean, requireNoArgConstructor: Boolean): Subclass =
    new Subclass(superclassName, isModule, requireNoArgConstructor)

  def annotated(annotationName: String, isModule: Boolean): Annotated =
    new Annotated(annotationName, isModule)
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
