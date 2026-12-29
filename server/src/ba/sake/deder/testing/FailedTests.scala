package ba.sake.deder.testing

import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.{*, given}
import ba.sake.deder.WildcardUtils
import ba.sake.deder.core.{DederGlobals, RequestContext, ServerNotification, ServerNotificationsLogger}

/** Remembers which tests of a module failed, so `deder exec -t test --failed` can run only them.
  *
  * A test stays recorded until it runs again without failing, or until a complete run (of all tests or of its whole
  * class) doesn't have it anymore. So running other tests in between doesn't lose it.
  */
object FailedTests extends StrictLogging {

  /** Goes before the test selectors in the arguments of a test task. */
  val Flag = "--failed"

  private case class Recorded(selectors: Seq[String]) derives JsonRW

  /** Runs the tests selected by `args` with `runTests`, and records those that fail in `outDir`. */
  def run(args: Seq[String], outDir: os.Path, notifications: ServerNotificationsLogger, moduleId: String)(
      runTests: DederTestOptions => DederTestResults
  ): DederTestResults = {
    val parsed = DederTestOptions.fromArgs(args)
    val (flags, selectors) = parsed.testSelectors.partition(_ == Flag)
    val options = parsed.copy(testSelectors = selectors)
    val recorded = load(outDir)

    def runAndRecord(options: DederTestOptions): (DederTestResults, Seq[String]) = {
      val results = runTests(options)
      val failed = update(recorded.getOrElse(Seq.empty), options, results, isCancelled)
      // e.g. the test JVM could not start: it is not known which tests fail
      val unknownFailures = !results.success && TestResultsSummary.failedSelectors(results).isEmpty
      if !unknownFailures then save(outDir, failed)
      (results, failed)
    }

    recorded match {
      case Some(allFailed) if flags.nonEmpty =>
        val failed = allFailed.filter(isSelected(_, selectors))
        if failed.isEmpty then {
          notifications.add(ServerNotification.logInfo("No failed tests to rerun", Some(moduleId)))
          DederTestResults.empty
        } else {
          notifications.add(ServerNotification.logInfo(s"Rerunning ${failed.size} failed test(s)", Some(moduleId)))
          // a failed class runs whole, including its failed tests
          val toRun = failed.filterNot(f => f.contains("#") && failed.contains(className(f)))
          val (results, stillFailed) = runAndRecord(options.copy(testSelectors = toRun))
          if options.frameworkArgs.nonEmpty then results.withUnmatchedSelectors(toRun)
          else if isCancelled then results
          else {
            val failedNow = TestResultsSummary.failedSelectors(results)
            results.copy(notRerun = failed.filter(f => stillFailed.contains(f) && !failedNow.contains(f)))
          }
        }
      case _ => // also with the flag, if the tests never ran: all of them could fail
        runAndRecord(options)._1.withUnmatchedSelectors(selectors)
    }
  }

  /** The failed tests after a run with `options`, when `recorded` ones failed before it. */
  private[testing] def update(
      recorded: Seq[String],
      options: DederTestOptions,
      results: DederTestResults,
      cancelled: Boolean
  ): Seq[String] = {
    // framework arguments can filter tests out
    val complete = !cancelled && options.frameworkArgs.isEmpty
    val skipped = TestResultsSummary.selectors(results, _ == DederTestStatus.Skipped).toSet
    val executed = TestResultsSummary.selectors(results, _ != DederTestStatus.Skipped).toSet
    val executedClasses = executed.map(className)
    val reportedClasses = results.suites.map(_.name).toSet

    def isResolved(failed: String): Boolean = {
      val cls = className(failed)
      val wholeClassSelected = options.testSelectors.isEmpty || isClassSelected(cls, options.testSelectors)
      val hasRun =
        if failed.contains("#") then executed.contains(failed)
        else !cancelled && wholeClassSelected && executedClasses.contains(cls)
      hasRun || complete && (
        options.testSelectors.isEmpty ||
          wholeClassSelected && reportedClasses.contains(cls) ||
          skipped.contains(failed) && isSelected(failed, options.testSelectors)
      )
    }
    (recorded.filterNot(isResolved) ++ TestResultsSummary.failedSelectors(results)).distinct.sorted
  }

  private def className(selector: String): String = selector.takeWhile(_ != '#')

  private def isClassSelected(cls: String, selectors: Seq[String]): Boolean = {
    val classSelectors = selectors.filterNot(_.contains("#"))
    classSelectors.nonEmpty && WildcardUtils.getMatches(Seq(cls), classSelectors).nonEmpty
  }

  private def isSelected(failed: String, selectors: Seq[String]): Boolean =
    selectors.isEmpty || isClassSelected(className(failed), selectors) || selectors.exists { selector =>
      selector.split("#", 2) match {
        case Array(cls, test) =>
          val failedTest = failed.stripPrefix(className(failed)).stripPrefix("#")
          // JUnit methods can be selected without their parameters
          WildcardUtils.getMatches(Seq(className(failed)), cls).nonEmpty &&
          (failedTest == test || failedTest.startsWith(s"$test("))
        case _ => false
      }
    }

  private def isCancelled: Boolean = {
    val requestId = RequestContext.current.get().requestId
    requestId != null && Option(DederGlobals.cancellationTokens.get(requestId)).exists(_.get())
  }

  private def file(outDir: os.Path): os.Path = outDir / "failed-tests.json"

  /** None if the tests never ran. */
  private def load(outDir: os.Path): Option[Seq[String]] =
    try Option.when(os.exists(file(outDir)))(os.read(file(outDir)).parseJson[Recorded].selectors)
    catch {
      case NonFatal(e) =>
        logger.warn(s"Could not read ${file(outDir)}", e)
        None
    }

  private def save(outDir: os.Path, selectors: Seq[String]): Unit =
    try os.write.over(file(outDir), Recorded(selectors).toJson(spaces = 2, sort = false), createFolders = true)
    catch {
      case NonFatal(e) =>
        logger.warn(s"Could not write ${file(outDir)}", e)
        // without the file all tests run, with an old one some failures would be missed
        try os.remove(file(outDir))
        catch { case NonFatal(_) => () }
    }
}
