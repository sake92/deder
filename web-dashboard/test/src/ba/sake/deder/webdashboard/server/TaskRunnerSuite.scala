package ba.sake.deder.webdashboard.server

import java.time.Instant
import munit.FunSuite
import ba.sake.deder.tooling.protocol.models.{Log, LogLevel, OutputEntry, OutputPage, RunSubprocess}
import ba.sake.deder.webdashboard.dtp.*
import ba.sake.deder.webdashboard.server.stubs.StubServer

class TaskRunnerSuite extends FunSuite {

  private val tasks = Seq("compile", "test", "run").map(TaskInfo(_, "", "", singleton = false))

  /** A server that runs every task instantly, with the given output lines and outcome. */
  private def server(success: Boolean, lines: Seq[String] = Seq.empty, extraEntries: Seq[OutputEntry] = Seq.empty): StubServer =
    StubServer(
      allTasks = tasks,
      runFn = (task, _) => Right(s"req-$task"),
      requestFn = id => StubServer.finishedRequest(id, id.stripPrefix("req-"), success, Seq("mod1")),
      outputFn = (_, from) => {
        val entries = lines.zipWithIndex.map((l, i) => StubServer.outputEntry(i.toLong, l)) ++ extraEntries
        OutputPage(next = entries.size.toLong, finished = true, truncated = false, entries = entries.drop(from.toInt))
      }
    )

  private def waitForDone(log: TaskExecutionLog): ExecEntry = {
    val deadline = System.currentTimeMillis() + 5000
    var entry = log.recent(1).head
    while (entry.status == ExecStatus.PENDING || entry.status == ExecStatus.RUNNING) &&
      System.currentTimeMillis() < deadline
    do {
      Thread.sleep(20)
      entry = log.recent(1).head
    }
    entry
  }

  test("trigger creates entry with PENDING then transitions to SUCCESS") {
    val log = TaskExecutionLog(10)
    val runner = TaskRunner(server(success = true, Seq("Running compile...", "Done: compile")), log, maxConcurrent = 3, pollMs = 10)
    val entry = runner.trigger("compile", Seq.empty)
    assertEquals(entry.status, ExecStatus.PENDING)
    assertEquals(entry.taskName, "compile")

    val completed = waitForDone(log)
    assertEquals(completed.status, ExecStatus.SUCCESS)
    assert(completed.endTime.isDefined, "endTime should be set")
    assert(completed.outcomes.nonEmpty, "outcomes should be non-empty")
    assertEquals(completed.requestId, Some("req-compile"))
    assert(completed.output.contains("Running compile"), completed.output)
    assert(completed.output.contains("Done: compile"), completed.output)
  }

  test("trigger with failing task marks FAILURE") {
    val log = TaskExecutionLog(10)
    val runner = TaskRunner(server(success = false), log, maxConcurrent = 3, pollMs = 10)
    runner.trigger("test", Seq.empty)
    val completed = waitForDone(log)
    assertEquals(completed.status, ExecStatus.FAILURE)
    assertEquals(completed.taskName, "test")
  }

  test("an unknown task fails right away") {
    val log = TaskExecutionLog(10)
    val entry = TaskRunner(server(success = true), log, maxConcurrent = 3).trigger("nonexistent", Seq.empty)
    assertEquals(entry.status, ExecStatus.FAILURE)
    assert(entry.error.exists(_.contains("not found")), entry.error)
  }

  test("a task the server rejects fails with its message") {
    val log = TaskExecutionLog(10)
    val rejecting = StubServer(allTasks = tasks :+ TaskInfo("nonexistent", "", "", false), runFn = (task, _) => Left(s"No '$task' tasks found"))
    val runner = TaskRunner(rejecting, log, maxConcurrent = 3, pollMs = 10)
    runner.trigger("nonexistent", Seq.empty)
    val completed = waitForDone(log)
    assertEquals(completed.status, ExecStatus.FAILURE)
    assert(completed.error.exists(_.contains("No 'nonexistent' tasks")), completed.error)
  }

  test("semaphore limits concurrent executions") {
    val log = TaskExecutionLog(20)
    val slow = StubServer(
      allTasks = tasks,
      runFn = (task, _) => Right(s"req-$task"),
      requestFn = id => StubServer.finishedRequest(id, "compile", success = true, Seq("mod1")),
      outputFn = (_, from) => OutputPage(next = from, finished = false, truncated = false) // never finishes
    )
    val runner = TaskRunner(slow, log, maxConcurrent = 2, pollMs = 50)
    runner.trigger("compile", Seq.empty)
    runner.trigger("compile", Seq.empty)
    runner.trigger("compile", Seq.empty)
    Thread.sleep(300)

    val running = log.recent(20).count(_.status == ExecStatus.RUNNING)
    assert(running <= 2, s"Should have at most 2 running, got $running")
    val pending = log.recent(20).count(_.status == ExecStatus.PENDING)
    assert(pending >= 1, s"Should have at least 1 pending, got $pending")
  }

  test("output and logs are captured, debug logs only at debug level") {
    val log = TaskExecutionLog(10)
    def logEntry(seq: Long, level: LogLevel, message: String): OutputEntry = Log(seq, Instant.EPOCH, level, message)
    val srv = server(
      success = true,
      Seq("line 1", "line 2"),
      Seq(logEntry(2, LogLevel.INFO, "log message"), logEntry(3, LogLevel.DEBUG, "debug message"))
    )
    val runner = TaskRunner(srv, log, maxConcurrent = 3, pollMs = 10)
    runner.trigger("compile", Seq.empty)
    val completed = waitForDone(log)
    assert(completed.output.contains("line 1"))
    assert(completed.output.contains("line 2"))
    assert(completed.output.contains("[INFO] log message"), completed.output)
    assert(!completed.output.contains("debug message"), completed.output)
  }

  test("a task that wants to run a process gets a warning and no summary") {
    val log = TaskExecutionLog(10)
    val runSubprocess = RunSubprocess(0, Instant.EPOCH, watch = false, command = Seq("java", "-cp", "app.jar"))
    val runner = TaskRunner(server(success = true, extraEntries = Seq(runSubprocess)), log, maxConcurrent = 3, pollMs = 10)
    runner.trigger("run", Seq.empty)
    val completed = waitForDone(log)
    assert(completed.output.contains("Running processes via web dashboard is not supported"), completed.output)
    assertEquals(completed.renderedSummary, None)
  }
}
