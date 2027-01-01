package ba.sake.deder.testing.forked

import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal
import org.junit.platform.engine.{FilterResult, TestDescriptor, TestExecutionResult, TestSource, UniqueId}
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.engine.support.descriptor.{ClassSource, MethodSource}
import org.junit.platform.launcher.*
import org.junit.platform.launcher.core.{LauncherDiscoveryRequestBuilder, LauncherFactory}
import sbt.testing.{Selector as _, *}
import ba.sake.deder.testing.*

/** Runs all JUnit 5+ classes of this JVM in one JUnit Platform launch, like Maven and Gradle.
  *
  * jupiter-interface starts a launch per class. JUnit can then not see the other classes, so `@Isolated` and
  * `@ResourceLock` have no effect when classes run in parallel.
  *
  * It is compiled against the oldest supported JUnit Platform, but runs with the project's version: use only old APIs.
  */
class JUnitPlatformRunner(
    testParallelism: Int,
    classLoader: ClassLoader,
    logger: TestRunnerLogger,
    hooks: ForkRunnerHooks
) extends FrameworkRunner {

  override def run(tests: Seq[SelectedTest], frameworkArgs: Seq[String], handler: DederTestEventHandler): Boolean =
    JUnitPlatformRunner.tagFilters(frameworkArgs) match {
      case None =>
        logger.debug(s"Running each JUnit class separately, because of the arguments: ${frameworkArgs.mkString(" ")}")
        false
      case Some(tagFilters) =>
        try {
          val request = LauncherDiscoveryRequestBuilder
            .request()
            .selectors(tests.map(_.className).distinct.map(DiscoverySelectors.selectClass(_)).asJava)
            .filters(tagFilters*)
            .filters(methodFilter(tests))
            .configurationParameters(parallelismParameters.asJava)
            .build()
          val launcher = LauncherFactory.create()
          val plan = launcher.discover(request)
          val listener = new Listener(handler)
          launcher.execute(plan, listener)
          listener.finish()
        } catch {
          // e.g. a class that can't be loaded: it must not take the other classes down
          case e @ (NonFatal(_) | _: LinkageError) =>
            logger.warn(s"Running each JUnit class separately, because running them together failed: $e")
            false
        }
    }

  /** `testParallelism` as JUnit's own parallelism. The project's own JUnit settings win. */
  private def parallelismParameters: Map[String, String] =
    if testParallelism <= 1 then Map.empty
    else {
      val configured = configuredKeys
      def unlessConfigured(prefix: String, params: (String, String)*): Map[String, String] =
        if configured.exists(_.startsWith(prefix)) then Map.empty
        else params.map((k, v) => s"$prefix$k" -> v).toMap
      val n = testParallelism.toString
      unlessConfigured(
        "junit.jupiter.execution.parallel.",
        "enabled" -> "true",
        "mode.default" -> "same_thread",
        "mode.classes.default" -> "concurrent",
        "config.executor-service" -> "FORK_JOIN_POOL", // the default, JUnit 6 prints a notice if it is not set
        "config.strategy" -> "fixed",
        "config.fixed.parallelism" -> n,
        "config.fixed.max-pool-size" -> n
      ) ++ unlessConfigured(
        "junit.vintage.execution.parallel.",
        "enabled" -> "true",
        "classes" -> "true",
        "pool-size" -> n
      )
    }

  private def configuredKeys: Set[String] = {
    val file = new java.util.Properties()
    Option(classLoader.getResourceAsStream("junit-platform.properties")).foreach(in => Using.resource(in)(file.load))
    (file.stringPropertyNames().asScala ++ System.getProperties.stringPropertyNames().asScala).toSet
  }

  /** Keeps only the selected methods of classes selected with `MyTest#method`. */
  private def methodFilter(tests: Seq[SelectedTest]): PostDiscoveryFilter = {
    // None: the whole class
    val methodsByClass: Map[String, Option[Set[String]]] = tests.groupMap(_.className)(_.selector).map { (cls, selectors) =>
      val methods = selectors.collect { case s: TestSelector => s.testName() }
      cls -> Option.when(methods.size == selectors.size)(methods.toSet)
    }
    (descriptor: TestDescriptor) =>
      descriptor.getSource.orElse(null) match {
        case source: MethodSource =>
          // a method of a nested class belongs to the outer class
          val selected = methodsByClass
            .collectFirst { case (cls, methods) if isSameOrNested(cls, source.getClassName) => methods }
            .flatten
          FilterResult.includedIf(selected.forall(_.exists(matchesMethod(_, source))))
        case _ => FilterResult.included("not a method")
      }
  }

  private def isSameOrNested(outer: String, cls: String): Boolean = cls == outer || cls.startsWith(outer + "$")

  /** `selected` is `method`, `method(Path)` or, for one invocation of a parameterized test, `method(Path):[1] a`. */
  private def matchesMethod(selected: String, source: MethodSource): Boolean = {
    val full = JUnitPlatformRunner.methodName(source)
    selected == source.getMethodName || selected == full || selected.startsWith(full + ":")
  }

  private class Listener(handler: DederTestEventHandler) extends TestExecutionListener {
    @volatile private var plan: TestPlan = scala.compiletime.uninitialized
    @volatile private var anyClassStarted = false
    @volatile private var engineFailure: Option[(TestIdentifier, Throwable)] = None
    private val startTimes = new ConcurrentHashMap[String, java.lang.Long]()
    // While a thread waits for its children, JUnit may run another class on it, so suites are nested per thread.
    private val previousSuites = ThreadLocal.withInitial[List[String]](() => Nil)

    /** False if nothing ran because an engine failed, e.g. in discovery: classes must then run separately. */
    def finish(): Boolean = engineFailure match {
      case Some((engine, error)) if !anyClassStarted =>
        logger.warn(s"Running each JUnit class separately, because ${engine.getDisplayName} failed: $error")
        false
      case Some((engine, error)) =>
        report(engine, engine.getDisplayName, Status.Error, Some(error))
        true
      case None => true
    }

    override def testPlanExecutionStarted(testPlan: TestPlan): Unit = plan = testPlan

    override def executionStarted(id: TestIdentifier): Unit = {
      startTimes.put(id.getUniqueId, System.currentTimeMillis())
      suiteOf(id).foreach { (suite, isSuite) =>
        if isSuite then {
          anyClassStarted = true
          hooks.capture.openSuite(suite)
          hooks.reporter.emit(ForkedTestEnvelope.SuiteStarted(suite, Thread.currentThread().getId))
        }
        previousSuites.set(hooks.capture.attachThread(suite) :: previousSuites.get())
      }
    }

    override def executionSkipped(id: TestIdentifier, reason: String): Unit =
      suiteOf(id).foreach { (suite, _) => report(id, suite, Status.Skipped, None) }

    override def executionFinished(id: TestIdentifier, result: TestExecutionResult): Unit = {
      val error = Option(result.getThrowable.orElse(null))
      suiteOf(id) match {
        case None =>
          if result.getStatus == TestExecutionResult.Status.FAILED then
            engineFailure = Some((id, error.getOrElse(new RuntimeException("unknown error"))))
        case Some((suite, isSuite)) =>
          result.getStatus match {
            case TestExecutionResult.Status.SUCCESSFUL =>
              if id.isTest then report(id, suite, Status.Success, None)
            case TestExecutionResult.Status.ABORTED => report(id, suite, Status.Canceled, error)
            case TestExecutionResult.Status.FAILED  => report(id, suite, Status.Failure, error)
          }
          previousSuites.get() match {
            case previous :: rest =>
              hooks.capture.attachThread(previous)
              previousSuites.set(rest)
            case Nil =>
          }
          if isSuite then {
            val output = hooks.capture.closeSuite(suite)
            hooks.reporter.emit(ForkedTestEnvelope.SuiteCompleted(suite, Thread.currentThread().getId, output))
          }
      }
    }

    /** The class (or `@Suite`) directly under the engine, and if `id` is that class. None for engines. */
    private def suiteOf(id: TestIdentifier): Option[(String, Boolean)] = {
      val path = Iterator.iterate(Option(id))(_.flatMap(i => Option(plan.getParent(i).orElse(null)))).takeWhile(_.isDefined).flatten.toSeq
      Option.when(path.size > 1) {
        val top = path(path.size - 2)
        val name = top.getSource.orElse(null) match {
          case source: ClassSource => source.getClassName
          case _                   => top.getLegacyReportingName
        }
        (name, path.size == 2)
      }
    }

    private def report(id: TestIdentifier, suite: String, status: Status, error: Option[Throwable]): Unit = {
      val millis = Option(startTimes.get(id.getUniqueId)).fold(0L)(System.currentTimeMillis() - _)
      val event = JUnitPlatformRunner.PlatformEvent(suite, JUnitPlatformRunner.selector(id, suite), status, error, millis)
      if status == Status.Success then {
        val name = event.selector match {
          case s: TestSelector       => s"$suite#${s.testName}"
          case s: NestedTestSelector => s"$suite${s.suiteId}#${s.testName}"
          case _                     => suite
        }
        logger.debug(s"Test ${DederTestNames.forConsole(name)} finished, took ${millis / 1000.0}s")
      }
      handler.forSuite(suite).handle(event)
    }
  }
}

object JUnitPlatformRunner {

  /** The arguments of jupiter-interface that are supported here. None if there are others. */
  private def tagFilters(args: Seq[String]): Option[Seq[PostDiscoveryFilter]] = {
    def tags(arg: String) = arg.dropWhile(_ != '=').drop(1).split(',').map(_.trim).filter(_.nonEmpty).toSeq.asJava
    val filters = args.collect {
      case a if a.startsWith("--include-tags=") => TagFilter.includeTags(tags(a))
      case a if a.startsWith("--exclude-tags=") => TagFilter.excludeTags(tags(a))
    }
    // -v only makes jupiter-interface print more, tests are always printed here
    Option.when(filters.size == args.count(_ != "-v"))(filters)
  }

  /** `method(Path, int)`: the same names as jupiter-interface, they are used in reports and to rerun tests. */
  private def methodName(source: MethodSource): String = {
    val types = Option(source.getMethodParameterTypes).filter(_.nonEmpty).toSeq.flatMap(_.split(",\\s*"))
    s"${source.getMethodName}(${types.map(t => t.substring(t.lastIndexOf('.') + 1)).mkString(", ")})"
  }

  private def selector(id: TestIdentifier, suite: String): sbt.testing.Selector = {
    def nestedIn(cls: String) = Option.when(cls != suite)(cls.stripPrefix(suite))
    (id.getSource.orElse(null): TestSource | Null) match {
      case source: MethodSource =>
        nestedIn(source.getClassName) match {
          case Some(nested) => new NestedTestSelector(nested, methodName(source))
          case None =>
            val isInvocation = UniqueId.parse(id.getUniqueId).getSegments.asScala.lastOption
              .exists(s => s.getType == "dynamic-test" || s.getType == "test-template-invocation")
            new TestSelector(methodName(source) + (if isInvocation then s":${id.getDisplayName}" else ""))
        }
      case source: ClassSource if source.getClassName != suite =>
        new NestedSuiteSelector(source.getClassName.stripPrefix(suite))
      case _ => new SuiteSelector
    }
  }

  private case class PlatformEvent(
      fullyQualifiedName: String,
      selector: sbt.testing.Selector,
      status: Status,
      error: Option[Throwable],
      duration: Long
  ) extends Event {
    def fingerprint(): Fingerprint = null
    def throwable(): OptionalThrowable = error.fold(new OptionalThrowable)(new OptionalThrowable(_))
  }
}
