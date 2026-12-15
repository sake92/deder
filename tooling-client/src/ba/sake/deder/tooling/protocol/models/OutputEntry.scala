package ba.sake.deder.tooling.protocol.models
import java.time.Instant
import ba.sake.tupson.*
@discriminator("kind") sealed trait OutputEntry derives JsonRW
case class Output(seq: Long, time: Instant, text: String) extends OutputEntry()
case class Log(seq: Long, time: Instant, level: LogLevel, message: String, moduleId: Option[String] = None) extends OutputEntry()
case class TaskProgress(seq: Long, time: Instant, moduleId: String, task: String, progress: Long, total: Long) extends OutputEntry()
case class CompileStarted(seq: Long, time: Instant, moduleId: String, files: Seq[String] = Seq.empty) extends OutputEntry()
case class CompileDiagnostic(seq: Long, time: Instant, moduleId: String, severity: Severity, message: String, path: Option[String] = None, line: Option[Long] = None, column: Option[Long] = None) extends OutputEntry()
case class CompileFinished(seq: Long, time: Instant, moduleId: String, errors: Long, warnings: Long) extends OutputEntry()
case class RunSubprocess(seq: Long, time: Instant, watch: Boolean, command: Seq[String] = Seq.empty, env: Map[String, String] = Map.empty) extends OutputEntry()
case class RequestFinished(seq: Long, time: Instant, success: Boolean) extends OutputEntry()

/** An entry kind added by a newer Deder server: skip it. */
@fallback case class UnknownEntry(kind: String) extends OutputEntry()
