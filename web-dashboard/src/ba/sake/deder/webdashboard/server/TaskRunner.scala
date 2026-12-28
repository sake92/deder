package ba.sake.deder.webdashboard.server

import java.time.Instant
import java.util.UUID
import java.util.concurrent.{ConcurrentHashMap, Executors, Semaphore}
import ba.sake.deder.tooling.protocol.models.{Finished, LogLevel, RunSubprocess}
import ba.sake.deder.webdashboard.dtp.DederServer

/** Runs tasks through the Deder Tooling Protocol (`tasks/run`) and follows their output (`requests/output`). If a task asks
  * for a process (e.g. `run`), it is started here, like the CLI client does.
  *
  * @param maxConcurrent
  *   how many tasks run at the same time; processes started by them don't count, they can run for hours
  */
class TaskRunner(
    server: DederServer,
    log: TaskExecutionLog,
    maxConcurrent: Int,
    pollMs: Long = 300,
    processes: TaskProcesses = TaskProcesses()
):
  private val executor = Executors.newVirtualThreadPerTaskExecutor()
  private val semaphore = new Semaphore(maxConcurrent)
  private val executions = new ConcurrentHashMap[String, TaskRunner.Execution]()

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
    val execution = TaskRunner.Execution(execId, taskName, moduleIds, logLevel)
    executions.put(execId, execution)
    executor.submit(new Runnable { def run(): Unit = execute(execution) })
    entry

  /** Cancels the task, or stops the process it started. Returns false if there is nothing to cancel. */
  def cancel(execId: String): Boolean =
    Option(executions.get(execId)).exists { execution =>
      val (requestId, process) = execution.synchronized {
        execution.cancelled = true
        (execution.requestId, execution.process)
      }
      log.update(execId) { e =>
        if e.status.isActive then e.copy(status = ExecStatus.CANCELLED, endTime = Some(Instant.now())) else e
      }
      process match
        case Some(p) =>
          // in the background, it can take a few seconds
          executor.submit(new Runnable { def run(): Unit = processes.stop(p) })
          true
        case None => requestId.forall(server.cancelRequest)
    }

  /** Stops the processes started by tasks. */
  def close(): Unit = processes.close()

  private def execute(execution: TaskRunner.Execution): Unit =
    val execId = execution.execId
    val output = OutputBuffer()
    try
      semaphore.acquire()
      val subprocess = try runTask(execution, output) finally semaphore.release()
      subprocess.foreach(runProcess(execution, _, output))
    catch
      case e: Exception =>
        finish(execId, ExecStatus.FAILURE, output, Some(Option(e.getMessage).getOrElse(e.toString)))
    finally executions.remove(execId)

  /** Runs the task, and returns the process to start after it, if any. */
  private def runTask(execution: TaskRunner.Execution, output: OutputBuffer): Option[RunSubprocess] =
    val execId = execution.execId
    if execution.isCancelled then
      finish(execId, ExecStatus.CANCELLED, output)
      None
    else
      server.runTask(execution.taskName, execution.moduleIds) match
        case Left(error) =>
          finish(execId, ExecStatus.FAILURE, output, Some(error))
          None
        case Right(requestId) =>
          val cancelled = execution.synchronized {
            execution.requestId = Some(requestId)
            execution.cancelled
          }
          if cancelled then server.cancelRequest(requestId)
          else log.update(execId)(_.copy(status = ExecStatus.RUNNING, requestId = Some(requestId)))
          follow(execution, requestId, output)

  private def follow(execution: TaskRunner.Execution, requestId: String, output: OutputBuffer): Option[RunSubprocess] =
    val execId = execution.execId
    var next = 0L
    var subprocess = Option.empty[RunSubprocess]
    var done = false
    while !done do
      val page = server.output(requestId, next)
      page.entries.foreach { e =>
        // only the first one is run, like in the CLI
        subprocess = subprocess.orElse(DederServer.runSubprocess(e))
        DederServer.formatEntry(e, execution.logLevel).foreach(line => output.append(s"$line\n"))
      }
      next = page.next
      log.update(execId)(_.copy(output = output.content))
      done = page.finished
      if !done then Thread.sleep(pollMs)
    val finished = server.request(requestId).finished
    val outcomes = finished.map(_.outcomes).getOrElse(Seq.empty).map(o =>
      ExecModuleOutcome(o.moduleId, o.success, o.error, o.fromCache)
    )
    log.update(execId)(_.copy(
      outcomes = outcomes,
      renderedSummary = if subprocess.isDefined then None else finished.flatMap(_.summary)
    ))
    val success = finished.exists(_.success)
    val needsTerminal = TaskRunner.terminalTasks(execution.taskName)
    if success && subprocess.isDefined && !needsTerminal then subprocess
    else
      if subprocess.isDefined && needsTerminal then
        output.append(s"\n[WARN] '${execution.taskName}' needs a terminal, run it with `deder exec -t ${execution.taskName}`\n")
      finishTask(execId, finished, output)
      None

  private def finishTask(execId: String, finished: Option[Finished], output: OutputBuffer): Unit =
    val success = finished.exists(_.success)
    val status =
      if success then ExecStatus.SUCCESS
      else if finished.exists(_.cancelled.contains(true)) then ExecStatus.CANCELLED
      else ExecStatus.FAILURE
    finish(execId, status, output, if success then None else finished.flatMap(_.error))

  /** Starts the process and follows its output until it exits. */
  private def runProcess(execution: TaskRunner.Execution, subprocess: RunSubprocess, output: OutputBuffer): Unit =
    val execId = execution.execId
    if execution.isCancelled then finish(execId, ExecStatus.CANCELLED, output)
    else
      val process = processes.start(subprocess.command, subprocess.env, output.append)
      val cancelled = execution.synchronized {
        execution.process = Some(process)
        execution.cancelled
      }
      // cancelled while it was starting
      if cancelled then processes.stop(process)
      log.update(execId)(_.copy(pid = Some(process.pid)))
      var exitCode = Option.empty[Int]
      while exitCode.isEmpty do
        exitCode = process.waitFor(pollMs)
        log.update(execId)(_.copy(output = output.content))
      exitCode.foreach { code =>
        if process.isStopped then finish(execId, ExecStatus.CANCELLED, output)
        else if code == 0 then finish(execId, ExecStatus.SUCCESS, output)
        else finish(execId, ExecStatus.FAILURE, output, Some(s"Process exited with code $code"))
      }

  private def finish(execId: String, status: ExecStatus, output: OutputBuffer, error: Option[String] = None): Unit =
    log.update(execId)(
      _.copy(status = status, endTime = Some(Instant.now()), output = output.content, error = error)
    )

object TaskRunner:
  /** Tasks whose process is of no use without a terminal. */
  private val terminalTasks = Set("repl")

  /** A task being run; the mutable state is guarded by `this`. */
  private class Execution(
      val execId: String,
      val taskName: String,
      val moduleIds: Seq[String],
      val logLevel: LogLevel
  ):
    var cancelled: Boolean = false
    var requestId: Option[String] = None
    var process: Option[TaskProcess] = None

    def isCancelled: Boolean = synchronized(cancelled)
