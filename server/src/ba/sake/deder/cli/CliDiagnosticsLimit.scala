package ba.sake.deder.cli

import ba.sake.deder.core.{LogLevel, RequestContext, ServerNotification}

/** Shows only the first errors and warnings of each module, and how many more there are. One mistake can cause hundreds
  * of them, and the first ones are usually the real problem. IDEs and the Tooling Protocol always get all of them.
  *
  * @param max
  *   errors, and as many warnings, in one compilation of a module. `--log-level debug` shows all
  */
final class CliDiagnosticsLimit(
    emit: CliServerMessage => Unit,
    ctx: RequestContext,
    max: Int = CliDiagnosticsLimit.DefaultMax
) {
  private case class Counts(errors: Int = 0, warnings: Int = 0)

  private val countsByModule = scala.collection.mutable.Map.empty[String, Counts]
  private val showsAll = ctx.logLevel.ordinal >= LogLevel.DEBUG.ordinal

  /** Returns false if the notification must not be shown. */
  def handle(notification: ServerNotification): Boolean = synchronized {
    notification match {
      case _ if showsAll => true
      case ServerNotification.CompileStarted(moduleId, _) =>
        countsByModule.remove(moduleId)
        true
      case ServerNotification.CompileDiagnostic(moduleId, problem) =>
        problem.severity() match {
          case xsbti.Severity.Error => countError(moduleId)
          case xsbti.Severity.Warn  => countWarning(moduleId)
          case _                    => true
        }
      case ServerNotification.Log(level, _, _, Some(moduleId), Some(ServerNotification.DiagnosticSource)) =>
        level match {
          case ServerNotification.LogLevel.ERROR   => countError(moduleId)
          case ServerNotification.LogLevel.WARNING => countWarning(moduleId)
          case _                                   => true
        }
      case ServerNotification.CompileFinished(moduleId, _, _) =>
        emitRest(moduleId)
        true
      case ServerNotification.CompileFailed(moduleId, _, _) =>
        emitRest(moduleId)
        true
      case _ => true
    }
  }

  private def countError(moduleId: String): Boolean = {
    val counts = countsByModule.getOrElse(moduleId, Counts())
    countsByModule.update(moduleId, counts.copy(errors = counts.errors + 1))
    counts.errors < max
  }

  private def countWarning(moduleId: String): Boolean = {
    val counts = countsByModule.getOrElse(moduleId, Counts())
    countsByModule.update(moduleId, counts.copy(warnings = counts.warnings + 1))
    counts.warnings < max
  }

  private def emitRest(moduleId: String): Unit =
    countsByModule.remove(moduleId).foreach { counts =>
      def emitMore(count: Int, name: String, level: LogLevel): Unit = {
        val more = count - max
        if more > 0 && level.ordinal <= ctx.logLevel.ordinal then
          val names = if more == 1 then name else s"${name}s"
          emit(CliServerMessage.log(s"... and $more more $names, use `--log-level debug` to see all", level, Some(moduleId), ctx))
      }
      emitMore(counts.warnings, "warning", LogLevel.WARNING)
      emitMore(counts.errors, "error", LogLevel.ERROR)
    }
}

object CliDiagnosticsLimit {
  val DefaultMax = 50
}
