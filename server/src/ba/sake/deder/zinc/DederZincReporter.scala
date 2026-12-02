package ba.sake.deder.zinc

import xsbti.*
import ba.sake.deder.ServerNotificationsLogger
import ba.sake.deder.ServerNotification

class DederZincReporter(
    moduleId: String,
    notifications: ServerNotificationsLogger,
    logger: Logger,
    maxErrors: Int = 100
) extends Reporter {

  private var _problems = Vector.empty[Problem]
  private var _hasErrors = false
  private var _hasWarnings = false
  var printSummaryCalled = false

  override def reset(): Unit = synchronized {
    _problems = Vector.empty
    _hasErrors = false
    _hasWarnings = false
  }

  override def hasErrors(): Boolean = synchronized { _hasErrors }

  override def hasWarnings(): Boolean = synchronized { _hasWarnings }

  override def printSummary(): Unit = synchronized {
    val errorsCount = _problems.count(_.severity == Severity.Error)
    val warningsCount = _problems.count(_.severity == Severity.Warn)
    // Zinc calls printSummary also when compilation fails
    notifications.add(
      if errorsCount > 0 then ServerNotification.CompileFailed(moduleId, errorsCount, warningsCount)
      else ServerNotification.CompileFinished(moduleId, errorsCount, warningsCount)
    )
    printSummaryCalled = true
  }

  override def problems(): Array[Problem] = synchronized { _problems.toArray }

  override def log(problem: Problem): Unit = synchronized {
    _problems = _problems.appended(problem)

    problem.severity() match {
      case Severity.Error => _hasErrors = true
      case Severity.Warn  => _hasWarnings = true
      case _              =>
    }

    notifications.add(
      ServerNotification.CompileDiagnostic(moduleId, problem)
    )
  }

  override def comment(pos: Position, msg: String): Unit = {
    logger.info(() => msg)
  }

}
