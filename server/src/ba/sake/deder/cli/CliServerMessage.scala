package ba.sake.deder.cli

import ba.sake.deder.core.{LogLevel, ServerNotification, DederGlobals, RequestContext}
import ba.sake.deder.cli
import ba.sake.tupson.JsonRW

enum CliServerMessage derives JsonRW {
  /** @param partial true when this is a non-final chunk of a larger text: the client must NOT add a newline after it */
  case Output(text: String, partial: Boolean = false)
  case Log(text: String, level: LogLevel, partial: Boolean = false)
  case RunSubprocess(cmd: Seq[String], envVars: Map[String, String], watch: Boolean)
  case Exit(exitCode: Int, serverShuttingDown: Boolean = false)
}

object CliServerMessage {
  // `ctx` is a parameter because these are often called from plain (non-Ox) threads, e.g. forked-test output readers,
  // where `RequestContext.current` is the default context (colors on, INFO). Callers should pass the request's context.
  def info(text: String, ctx: RequestContext = RequestContext.current.get()): CliServerMessage.Log =
    log(text, LogLevel.INFO, ctx = ctx)

  def log(
      text: String,
      msgLevel: LogLevel,
      moduleId: Option[String] = None,
      ctx: RequestContext = RequestContext.current.get()
  ): CliServerMessage.Log = {
    val showLevel = ctx.logLevel.ordinal >= LogLevel.DEBUG.ordinal
    val levelName = msgLevel.toString.toLowerCase
    val levelColor = msgLevel match {
      case LogLevel.ERROR   => fansi.Color.Red
      case LogLevel.WARNING => fansi.Color.Yellow
      case LogLevel.INFO    => fansi.Color.Green
      case LogLevel.DEBUG   => fansi.Color.LightGreen
      case LogLevel.TRACE   => fansi.Color.LightGray
    }
    val prefix =
      (if showLevel then s"[${if ctx.noColor then levelName else levelColor(levelName)}] " else "") +
        moduleId.fold("")(mod => s"[${if ctx.noColor then mod else ModuleColors.attr(mod)(mod)}] ")
    // every line of a module has its prefix, because lines of other modules can come after it
    val lines = if moduleId.isDefined then linesOf(fansi.Str(text)) else Seq(fansi.Str(text))
    val renderedLines = lines.map { line =>
      if ctx.noColor then line.plainText
      else if msgLevel == LogLevel.INFO then line.toString
      else levelColor(line).toString
    }
    CliServerMessage.Log(renderedLines.map(line => s"$prefix$line").mkString("\n"), msgLevel)
  }

  private def linesOf(text: fansi.Str): Seq[fansi.Str] = {
    val lineLengths = text.plainText.split("\n", -1).toSeq.map(_.length)
    val starts = lineLengths.scanLeft(0)((start, length) => start + length + 1)
    starts.zip(lineLengths).map((start, length) => text.substring(start, start + length))
  }

  def fromServerNotification(
      sn: ServerNotification,
      ctx: RequestContext = RequestContext.current.get()
  ): Option[CliServerMessage] = sn match {
    case m: ServerNotification.Output =>
      Some(CliServerMessage.Output(m.text))
    case m: ServerNotification.Log =>
      val level = m.level match {
        case ServerNotification.LogLevel.ERROR   => LogLevel.ERROR
        case ServerNotification.LogLevel.WARNING => LogLevel.WARNING
        case ServerNotification.LogLevel.INFO    => LogLevel.INFO
        case ServerNotification.LogLevel.DEBUG   => LogLevel.DEBUG
        case ServerNotification.LogLevel.TRACE   => LogLevel.TRACE
      }
      Some(log(m.message, level, m.moduleId, ctx))
    case tp: ServerNotification.TaskProgress =>
      None
    case cs: ServerNotification.CompileStarted =>
      None
    case cd: ServerNotification.CompileDiagnostic =>
      val level = cd.problem.severity() match
        case xsbti.Severity.Error => LogLevel.ERROR
        case xsbti.Severity.Warn  => LogLevel.WARNING
        case _                    => LogLevel.INFO
      val location = formatDiagnosticLocation(cd.problem)
      val text = location match
        case Some(loc) => s"$loc: ${cd.problem.message()}"
        case None      => cd.problem.message()
      Some(log(text, level, Some(cd.moduleId), ctx))
    case cs: ServerNotification.CompileFinished =>
      None
    case cf: ServerNotification.CompileFailed =>
      None
    case rs: ServerNotification.RunSubprocess =>
      Some(CliServerMessage.RunSubprocess(rs.cmd, rs.envVars, rs.watch))
    case ServerNotification.RequestFinished(success) =>
      Some(CliServerMessage.Exit(if success then 0 else 1))
  }

  private def formatDiagnosticLocation(problem: xsbti.Problem): Option[String] =
    val pos = problem.position()
    val srcOpt = pos.sourceFile()
    if srcOpt.isPresent then
      val f = srcOpt.get()
      val abs = os.Path(f.toPath.toAbsolutePath())
      val relPath =
        if abs.startsWith(DederGlobals.projectRootDir) then abs.relativeTo(DederGlobals.projectRootDir).toString()
        else abs.toString()
      val line = pos.startLine().orElse(0)
      val col = pos.startColumn().orElse(0)
      if line > 0 && col > 0 then Some(s"$relPath:$line:$col")
      else if line > 0 then Some(s"$relPath:$line")
      else Some(relPath)
    else None
}
