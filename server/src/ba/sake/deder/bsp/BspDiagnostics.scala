package ba.sake.deder.bsp

import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ch.epfl.scala.bsp4j.{CompileResult as _, *}
import ba.sake.deder.core.{BuildProblem, CompileDiagnostic, CompileResult as DederCompileResult, CompileSeverity}

/** Publishes compile diagnostics and build problems to a BSP client, and resets the ones that are gone.
  *
  * @param client
  *   a function, because the client is known only after the connection is set up
  */
private[bsp] class BspDiagnostics(
    client: () => BuildClient,
    targetIdOf: String => Option[BuildTargetIdentifier],
    visibleModuleIds: () => Set[String]
) extends StrictLogging {

  // moduleId -> URIs of files last published by publishCompileResult.
  // Lets us publish empty resets for files that left the module (renamed/deleted) —
  // the only way a BSP client clears stale IDE markers.
  private val lastPublishedDiagnosticFiles = new ConcurrentHashMap[String, Set[String]]

  // file URI -> build target its build problems were last published under
  private var lastBuildProblemTargets = Map.empty[String, BuildTargetIdentifier]

  /** Publishes build problems (dependencies that don't resolve, config errors) as diagnostics in the config files.
    * Each file's problems go under one build target, so the same problem isn't listed once per module: the first
    * affected visible module, or any visible module for a problem of the whole project. A file that has no problems
    * any more gets an empty reset under the target it had.
    */
  def publishBuildProblems(problems: Seq[BuildProblem]): Unit = synchronized {
    try {
      val visibleIds = visibleModuleIds().toSeq.sorted
      val byFile: Map[String, (BuildTargetIdentifier, Seq[BuildProblem])] =
        problems.groupBy(_.file).toSeq.flatMap { (file, ps) =>
          val affected = ps.flatMap(_.moduleIds).distinct.sorted
          val owner = affected.find(visibleIds.contains).orElse(visibleIds.headOption)
          owner.flatMap(targetIdOf).map(targetId => file.toNIO.toUri.toString -> (targetId, ps))
        }.toMap
      lastBuildProblemTargets.foreach { (uri, target) =>
        if !byFile.get(uri).exists(_._1 == target) then
          client().onBuildPublishDiagnostics(
            PublishDiagnosticsParams(TextDocumentIdentifier(uri), target, List.empty.asJava, true)
          )
      }
      byFile.foreach { case (uri, (target, ps)) =>
        client().onBuildPublishDiagnostics(
          PublishDiagnosticsParams(TextDocumentIdentifier(uri), target, ps.map(buildProblemDiagnostic).asJava, true)
        )
      }
      lastBuildProblemTargets = byFile.map { case (uri, (target, _)) => uri -> target }
    } catch {
      case NonFatal(e) => logger.warn(s"Failed to publish build problems to BSP client: ${e.getMessage}")
    }
  }

  /** Render the complete diagnostics picture for a module from a CompileResult: publish each known source file with
    * reset=true. Clean files (empty list) thereby clear stale IDE markers; files with diagnostics set them. Files that
    * were published before but are no longer part of the picture (renamed/deleted) receive an explicit empty reset —
    * without it the client never clears their stale markers. Used on cache hits and to finalize cache-miss compiles, so
    * both converge on identical, complete state.
    */
  def publishCompileResult(
      moduleId: String,
      result: DederCompileResult,
      targetId: BuildTargetIdentifier
  ): Unit = {
    val currentUris = result.diagnostics.map(fd => fd.file.absPath.toNIO.toUri.toString).toSet
    val previousUris = Option(lastPublishedDiagnosticFiles.put(moduleId, currentUris)).getOrElse(Set.empty)
    (previousUris -- currentUris).foreach { uri =>
      client().onBuildPublishDiagnostics(
        PublishDiagnosticsParams(TextDocumentIdentifier(uri), targetId, List.empty.asJava, true)
      )
    }
    result.diagnostics.foreach { fd =>
      val uri = fd.file.absPath.toNIO.toUri.toString
      val diags = fd.diagnostics.map(bspDiagnostic).asJava
      client().onBuildPublishDiagnostics(
        PublishDiagnosticsParams(TextDocumentIdentifier(uri), targetId, diags, true)
      )
    }
  }

  private def bspDiagnostic(d: CompileDiagnostic): Diagnostic = {
    val range = new Range(
      new Position(d.range.startLine, d.range.startChar),
      new Position(d.range.endLine, d.range.endChar)
    )
    val out = new Diagnostic(range, d.message)
    out.setSeverity(d.severity match {
      case CompileSeverity.Error   => DiagnosticSeverity.ERROR
      case CompileSeverity.Warning => DiagnosticSeverity.WARNING
      case CompileSeverity.Info    => DiagnosticSeverity.INFORMATION
      case CompileSeverity.Hint    => DiagnosticSeverity.HINT
    })
    d.code.foreach(out.setCode)
    out.setSource("deder")
    out
  }

  private def buildProblemDiagnostic(p: BuildProblem): Diagnostic = {
    val range = Range(Position(p.line, p.startColumn), Position(p.line, p.endColumn))
    val modules = if p.moduleIds.isEmpty then "" else s" (${p.moduleIds.mkString(", ")})"
    val lines = p.message.linesIterator.toSeq
    val message = (lines.headOption.map(_ + modules).toSeq ++ lines.drop(1)).mkString("\n")
    val d = new Diagnostic(range, message)
    d.setSeverity(DiagnosticSeverity.ERROR)
    d.setSource("deder")
    d
  }
}
