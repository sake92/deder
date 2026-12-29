package ba.sake.deder.cli

import java.time.Duration

import ba.sake.deder.core.{LogLevel, RequestContext, ServerNotification}
import ba.sake.deder.toPrettyString

final class CliCompileProgress(
    intervalMs: Long,
    emit: CliServerMessage => Unit,
    nowNanos: () => Long = System.nanoTime,
    ctx: RequestContext = RequestContext.current.get()
) {

  private case class CompileState(
      startedAtNanos: Long,
      lastCurrent: Long,
      lastTotal: Long,
      // Zinc actually compiles something (it often finds nothing to recompile, e.g. when only a dependency changed)
      zincCompiling: Boolean = false
  )

  private val intervalNanos = math.max(0L, intervalMs) * 1_000_000L
  private val states = scala.collection.mutable.Map.empty[String, CompileState]
  private var lastProgressAtNanos: Option[Long] = None

  /** Returns true when the notification belongs to compile-progress handling. */
  def handle(notification: ServerNotification): Boolean = synchronized {
    notification match {
      case ServerNotification.CompileStarted(moduleId, files) =>
        // No own "Compiling N sources..." line: `files` are all module sources, Zinc logs what it really compiles.
        if enabled then {
          val startedAt = nowNanos()
          states.update(moduleId, CompileState(startedAt, lastCurrent = 0L, lastTotal = files.size.toLong))
          lastProgressAtNanos = Some(startedAt)
        }
        true

      case ServerNotification.Log(_, _, message, Some(moduleId), Some("zinc")) if message.startsWith("Compiling ") =>
        // Zinc's "Compiling 1 Scala source to ..." line: it really started compiling. Still printed as a normal log.
        markZincCompiling(moduleId)
        false

      case ServerNotification.TaskProgress(moduleId, "compile", current, total) =>
        if enabled then handleProgress(moduleId, current, total)
        true

      case ServerNotification.CompileFinished(moduleId, _, _) =>
        if enabled then {
          // only when Zinc compiled something and we saw it start, otherwise the duration is meaningless
          states.remove(moduleId).filter(_.zincCompiling).foreach { state =>
            val elapsed = Duration.ofNanos(math.max(0L, nowNanos() - state.startedAtNanos)).toPrettyString
            emitInfo(moduleId, s"Compiled in $elapsed")
          }
        }
        true

      case ServerNotification.CompileFailed(moduleId, errors, warnings) =>
        if enabled then {
          states.remove(moduleId)
          val summary = failureSummary(errors, warnings)
          emit(CliServerMessage.log(summary, LogLevel.ERROR, Some(moduleId), ctx))
        }
        true

      case _ => false
    }
  }

  private def enabled: Boolean = intervalNanos > 0

  private def markZincCompiling(moduleId: String): Unit =
    states.get(moduleId).foreach(state => states.update(moduleId, state.copy(zincCompiling = true)))

  private def handleProgress(moduleId: String, current: Long, total: Long): Unit = {
    markZincCompiling(moduleId)
    val progressChanged = states.get(moduleId).forall(state => state.lastCurrent != current || state.lastTotal != total)
    states.get(moduleId).foreach { state =>
      states.update(moduleId, state.copy(lastCurrent = current, lastTotal = total))
    }
    val now = nowNanos()
    val intervalElapsed = lastProgressAtNanos.forall(last => now - last >= intervalNanos)
    if total > 0 && intervalElapsed && progressChanged then {
      lastProgressAtNanos = Some(now)
      val percentage = (current.toDouble / total * 100).toLong
      emitInfo(moduleId, s"Compile progress: $percentage%")
    }
  }

  private def failureSummary(errors: Int, warnings: Int): String = {
    val errorWord = if errors == 1 then "error" else "errors"
    val warningWord = if warnings == 1 then "warning" else "warnings"
    s"Compilation failed: $errors $errorWord, $warnings $warningWord"
  }

  private def emitInfo(moduleId: String, message: String): Unit =
    emit(CliServerMessage.log(message, LogLevel.INFO, Some(moduleId), ctx))
}
