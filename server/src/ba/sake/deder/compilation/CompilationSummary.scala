package ba.sake.deder.compilation

import java.time.Duration
import ba.sake.tupson.JsonRW
import ba.sake.deder.toPrettyString
import ba.sake.deder.tasks.TaskExecResult
import ba.sake.deder.core.{CompileResult, ModuleFailure, PlainTextWritable, Summarizable}

case class CompilationSummary(
    success: Boolean,
    totalModules: Int,
    totalErrors: Int,
    totalWarnings: Int,
    totalSourceCount: Int,
    totalDurationMillis: Long,
    modules: Map[String, CompileModuleInfo]
) derives JsonRW

case class CompileModuleInfo(
    errors: Int,
    warnings: Int,
    sourceCount: Int,
    failureReason: Option[String] = None,
    /** Module whose failure caused this one to be skipped (None when this module failed itself). */
    skippedBecauseOf: Option[String] = None,
    /** `file:line:col: message` of each compile error (plain text), for tools reading JSON output. */
    errorMessages: Seq[String] = Seq.empty,
    /** The compilation was cancelled (e.g. Ctrl-C), it did not fail. */
    cancelled: Boolean = false
) derives JsonRW {
  def success: Boolean = errors == 0 && failureReason.isEmpty
}

object CompilationSummary {

  private def plural(count: Int, word: String): String = if count == 1 then s"1 $word" else s"$count ${word}s"

  given PlainTextWritable[CompilationSummary] with {
    def write(summary: CompilationSummary): String = {
      val statusIcon =
        if summary.success then "✅ COMPILED"
        else if summary.modules.values.exists(_.cancelled) then "🚫 COMPILE CANCELLED"
        else "🔴 COMPILE FAILED"
      val moduleStr = if summary.totalModules == 1 then "1 module" else s"${summary.totalModules} modules"
      val sortedModules = summary.modules.toSeq.sortBy(_._1)
      val successfulModules = sortedModules.filter(_._2.success)
      val cancelledModules = sortedModules.filter(m => m._2.cancelled && m._2.skippedBecauseOf.isEmpty)
      val failedModules = sortedModules.filter(m => !m._2.success && m._2.skippedBecauseOf.isEmpty && !m._2.cancelled)
      val skippedModules = sortedModules.filter(_._2.skippedBecauseOf.isDefined)

      // Errors counts compiler diagnostics only: a module that failed before compiling (e.g. dependency
      // resolution) adds none, so the failed modules are counted separately.
      val failedStr = if failedModules.nonEmpty then s"Failed: ${failedModules.size}  │  " else ""
      val errorsStr = s"Errors: ${summary.totalErrors}"
      val warningsStr = s"Warnings: ${summary.totalWarnings}"
      val timeStr = Duration.ofMillis(summary.totalDurationMillis).toPrettyString
      val summaryLine = s"$statusIcon  $moduleStr  │  $failedStr$errorsStr  │  $warningsStr  │  $timeStr"
      val separator = "═" * summaryLine.length

      val successfulSection = successfulModules.map { case (moduleId, info) =>
        val warningsStr = if info.warnings > 0 then s" (${plural(info.warnings, "warning")})" else ""
        s"  ✅ COMPILED $moduleId$warningsStr"
      }.mkString("\n")

      val failedSection = failedModules.map { case (moduleId, info) =>
        val reason = info.failureReason.getOrElse(s"${plural(info.errors, "error")}, ${plural(info.warnings, "warning")}")
        s"  🔴 FAILED $moduleId ($reason)"
      }.mkString("\n")

      val cancelledSection = cancelledModules.map { case (moduleId, _) => s"  🚫 CANCELLED $moduleId" }.mkString("\n")

      val skippedSection = skippedModules.map { case (moduleId, info) =>
        s"  ⏭️  SKIPPED $moduleId (${info.failureReason.getOrElse("unknown")})"
      }.mkString("\n")

      Seq(
        separator,
        summaryLine,
        successfulSection,
        failedSection,
        cancelledSection,
        skippedSection,
        separator
      ).filter(_.trim.nonEmpty).mkString("\n")
    }
  }

  given Summarizable[CompileResult, CompilationSummary] with
    def summarize(resultsMap: Seq[(String, CompileResult)], failures: Seq[ModuleFailure], totalDuration: java.time.Duration): CompilationSummary = {
      val allResults = resultsMap.map(_._2)
      val successModules = resultsMap.map { case (id, cr) =>
        id -> CompileModuleInfo(cr.errors, cr.warnings, cr.sourceCount, errorMessages = TaskExecResult.compileErrorLines(cr))
      }.toMap
      val failureModules = failures.map { f =>
        f.moduleId -> CompileModuleInfo(
          errors = 0, warnings = 0, sourceCount = 0,
          failureReason = Some(f.causedBy.map(m => if f.cancelled then s"$m was cancelled" else s"$m failed").getOrElse(f.error.linesIterator.nextOption().getOrElse(f.error))),
          skippedBecauseOf = f.causedBy,
          cancelled = f.cancelled
        )
      }.toMap
      val allModules = successModules ++ failureModules
      CompilationSummary(
        success = allResults.forall(_.success) && failures.isEmpty,
        totalModules = successModules.size + failureModules.size,
        totalErrors = allResults.map(_.errors).sum,
        totalWarnings = allResults.map(_.warnings).sum,
        totalSourceCount = allResults.map(_.sourceCount).sum,
        totalDurationMillis = totalDuration.toMillis(),
        modules = allModules
      )
    }
}
