package ba.sake.deder.webdashboard.server

import java.time.Instant
import java.util.UUID
import java.util.concurrent.{Executors, Semaphore}
import ba.sake.deder.tooling.protocol.models.LogLevel
import ba.sake.deder.webdashboard.dtp.DederServer

/** Runs tasks through the Deder Tooling Protocol (`tasks/run`) and follows their output (`requests/output`). */
class TaskRunner(
    server: DederServer,
    log: TaskExecutionLog,
    maxConcurrent: Int,
    pollMs: Long = 300
):
  private val executor = Executors.newVirtualThreadPerTaskExecutor()
  private val semaphore = new Semaphore(maxConcurrent)

  /** Triggers a task execution. Returns immediately with a PENDING ExecEntry, or a FAILURE one for an unknown task. */
  def trigger(taskName: String, moduleIds: Seq[String], logLevel: LogLevel = LogLevel.INFO): ExecEntry =
    val knownTasks = server.allTasks.map(_.name).toSet
    if !knownTasks.contains(taskName) then
      val available = knownTasks.toSeq.sorted.mkString(", ")
      val failed = ExecEntry(
        execId = UUID.randomUUID().toString,
        taskName = taskName,
        moduleIds = moduleIds,
        startTime = Instant.now(),
        endTime = Some(Instant.now()),
        status = ExecStatus.FAILURE,
        output = "",
        outcomes = Seq.empty,
        renderedSummary = None,
        error = Some(s"Task '$taskName' not found. Available: $available"),
        requestId = None
      )
      log.add(failed)
      return failed
    val execId = UUID.randomUUID().toString
    val entry = ExecEntry(
      execId = execId,
      taskName = taskName,
      moduleIds = moduleIds,
      startTime = Instant.now(),
      endTime = None,
      status = ExecStatus.PENDING,
      output = "",
      outcomes = Seq.empty,
      renderedSummary = None,
      error = None,
      requestId = None
    )
    log.add(entry)
    executor.submit(new Runnable { def run(): Unit = execute(execId, taskName, moduleIds, logLevel) })
    entry

  private def execute(execId: String, taskName: String, moduleIds: Seq[String], logLevel: LogLevel): Unit =
    semaphore.acquire()
    try
      server.runTask(taskName, moduleIds) match
        case Left(error) =>
          log.update(execId)(_.copy(status = ExecStatus.FAILURE, endTime = Some(Instant.now()), error = Some(error)))
        case Right(requestId) =>
          log.update(execId)(_.copy(status = ExecStatus.RUNNING, requestId = Some(requestId)))
          follow(execId, requestId, logLevel)
    catch
      case e: Exception =>
        log.update(execId)(_.copy(
          status = ExecStatus.FAILURE,
          endTime = Some(Instant.now()),
          error = Some(Option(e.getMessage).getOrElse(e.toString))
        ))
    finally semaphore.release()

  private def follow(execId: String, requestId: String, logLevel: LogLevel): Unit =
    val output = new StringBuilder()
    var next = 0L
    var subprocessRequested = false
    var done = false
    while !done do
      val page = server.output(requestId, next)
      page.entries.foreach { e =>
        if DederServer.isRunSubprocess(e) then subprocessRequested = true
        DederServer.formatEntry(e, logLevel).foreach(line => output.append(line).append('\n'))
      }
      next = page.next
      log.update(execId)(_.copy(output = output.toString))
      done = page.finished
      if !done then Thread.sleep(pollMs)
    if subprocessRequested then output.append("\n[WARN] Running processes via web dashboard is not supported\n")
    val finished = server.request(requestId).finished
    val outcomes = finished.map(_.outcomes).getOrElse(Seq.empty).map(o =>
      ExecModuleOutcome(o.moduleId, o.success, o.error, o.fromCache)
    )
    val success = finished.exists(_.success)
    val cancelled = finished.flatMap(_.error).exists(_.contains("cancelled"))
    log.update(execId)(_.copy(
      status = if success then ExecStatus.SUCCESS else if cancelled then ExecStatus.CANCELLED else ExecStatus.FAILURE,
      endTime = Some(Instant.now()),
      outcomes = outcomes,
      output = output.toString,
      renderedSummary = if subprocessRequested then None else finished.flatMap(_.summary),
      error = if success then None else finished.flatMap(_.error)
    ))
