package ba.sake.deder.webdashboard.server

import java.nio.file.{Files, Path}
import java.time.Instant
import munit.FunSuite
import ba.sake.deder.tooling.protocol.models.{Log, LogLevel, OutputEntry, OutputPage, RunSubprocess}
import ba.sake.deder.webdashboard.dtp.*
import ba.sake.deder.webdashboard.server.stubs.StubServer

class TaskRunnerSuite extends FunSuite {

  private val tasks = Seq("compile", "test", "run", "repl", "fix").map(TaskInfo(_, "", "", singleton = false))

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

  private val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString

  /** Runs a Java source file, like `run` does with a module's main class. */
  private def javaProcess(body: String): RunSubprocess = {
    val file = Files.createTempDirectory("task-runner").resolve("Main.java")
    Files.writeString(file, s"public class Main { public static void main(String[] a) throws Exception { $body } }")
    RunSubprocess(0, Instant.EPOCH, watch = false, command = Seq(javaBin, file.toString), env = Map("GREETING" -> "hello"))
  }

  private val sleepForever = """System.out.print("started"); System.out.flush(); Thread.sleep(600_000);"""

  private def processRunner(process: RunSubprocess, log: TaskExecutionLog): TaskRunner =
    processesRunner(Seq(process), log)

  private def processesRunner(processes: Seq[RunSubprocess], log: TaskExecutionLog): TaskRunner =
    TaskRunner(server(success = true, extraEntries = processes), log, maxConcurrent = 3, pollMs = 10)

  private def waitUntil(what: String)(condition: => Boolean): Unit = {
    val deadline = System.currentTimeMillis() + 20_000
    while !condition && System.currentTimeMillis() < deadline do Thread.sleep(20)
    assert(condition, what)
  }

  private def waitForStarted(log: TaskExecutionLog, execId: String): ProcessHandle = {
    waitUntil("process should start")(log.get(execId).exists(e => e.pid.isDefined && e.output.contains("started")))
    ProcessHandle.of(log.get(execId).get.pid.get).get
  }

  test("a process is run with its env, its output is captured") {
    val log = TaskExecutionLog(10)
    val process = javaProcess("""System.out.println(System.getenv("GREETING")); System.err.println("to stderr");""")
    val entry = processRunner(process, log).trigger("run", Seq.empty)
    waitUntil("process should finish")(!log.get(entry.execId).get.status.isActive)
    val completed = log.get(entry.execId).get
    assertEquals(completed.status, ExecStatus.SUCCESS)
    assert(completed.output.contains("hello"), completed.output)
    assert(completed.output.contains("to stderr"), completed.output)
  }

  test("a process that exits with an error fails the execution") {
    val log = TaskExecutionLog(10)
    val entry = processRunner(javaProcess("System.exit(3);"), log).trigger("run", Seq.empty)
    waitUntil("process should finish")(!log.get(entry.execId).get.status.isActive)
    val completed = log.get(entry.execId).get
    assertEquals(completed.status, ExecStatus.FAILURE)
    assertEquals(completed.error, Some("Process exited with code 3"))
  }

  test("several processes are run one after another") {
    val log = TaskExecutionLog(10)
    val processes = Seq("first", "second", "third").map(s => javaProcess(s"""System.out.println("$s");"""))
    val entry = processesRunner(processes, log).trigger("fix", Seq.empty)
    waitUntil("processes should finish")(!log.get(entry.execId).get.status.isActive)
    val completed = log.get(entry.execId).get
    assertEquals(completed.status, ExecStatus.SUCCESS)
    assertEquals(completed.output.linesIterator.toSeq, Seq("first", "second", "third"))
  }

  test("processes after a failed one are not started") {
    val log = TaskExecutionLog(10)
    val processes = Seq(javaProcess("System.exit(3);"), javaProcess("""System.out.println("second");"""))
    val entry = processesRunner(processes, log).trigger("fix", Seq.empty)
    waitUntil("processes should finish")(!log.get(entry.execId).get.status.isActive)
    val completed = log.get(entry.execId).get
    assertEquals(completed.status, ExecStatus.FAILURE)
    assertEquals(completed.error, Some("Process exited with code 3"))
    assert(completed.output.contains("1 more process(es) not started"), completed.output)
    assert(!completed.output.contains("second"), completed.output)
  }

  test("processes after a stopped one are not started") {
    val log = TaskExecutionLog(10)
    val processes = Seq(javaProcess(sleepForever), javaProcess("""System.out.println("second");"""))
    val runner = processesRunner(processes, log)
    val entry = runner.trigger("fix", Seq.empty)
    val handle = waitForStarted(log, entry.execId)
    assert(runner.cancel(entry.execId))
    waitUntil("nothing should be left to run")(!runner.cancel(entry.execId))
    assert(!handle.isAlive)
    assertEquals(log.get(entry.execId).get.status, ExecStatus.CANCELLED)
    assert(!log.get(entry.execId).get.output.contains("second"))
  }

  test("cancel stops the process") {
    val log = TaskExecutionLog(10)
    val runner = processRunner(javaProcess(sleepForever), log)
    val entry = runner.trigger("run", Seq.empty)
    val handle = waitForStarted(log, entry.execId)
    assert(runner.cancel(entry.execId))
    waitUntil("process should be stopped")(!handle.isAlive)
    waitUntil("nothing should be left to cancel")(!runner.cancel(entry.execId))
    assertEquals(log.get(entry.execId).get.status, ExecStatus.CANCELLED)
  }

  test("running the same process again replaces it") {
    val log = TaskExecutionLog(10)
    val runner = processRunner(javaProcess(sleepForever), log)
    try {
      val first = runner.trigger("run", Seq.empty)
      val firstHandle = waitForStarted(log, first.execId)
      val second = runner.trigger("run", Seq.empty)
      val secondHandle = waitForStarted(log, second.execId)
      assert(!firstHandle.isAlive, "the first process should be stopped before the second starts")
      assert(secondHandle.isAlive)
      waitUntil("first execution should be cancelled")(log.get(first.execId).get.status == ExecStatus.CANCELLED)
    } finally runner.close()
  }

  test("a running process does not block other tasks, and close stops it") {
    val log = TaskExecutionLog(10)
    val process = javaProcess(sleepForever)
    val srv = StubServer(
      allTasks = tasks,
      runFn = (task, _) => Right(s"req-$task"),
      requestFn = id => StubServer.finishedRequest(id, id.stripPrefix("req-"), success = true, Seq("mod1")),
      outputFn = (id, _) =>
        OutputPage(next = 1, finished = true, truncated = false, entries = if id == "req-run" then Seq(process) else Seq.empty)
    )
    val runner = TaskRunner(srv, log, maxConcurrent = 1, pollMs = 10)
    val app = runner.trigger("run", Seq.empty)
    val handle = waitForStarted(log, app.execId)
    val compile = runner.trigger("compile", Seq.empty)
    waitUntil("compile should finish")(log.get(compile.execId).get.status == ExecStatus.SUCCESS)
    assert(handle.isAlive)
    runner.close()
    assert(!handle.isAlive, "close should stop the process")
  }

  test("a process of a failed task is not started") {
    val log = TaskExecutionLog(10)
    val srv = server(success = false, extraEntries = Seq(javaProcess(sleepForever)))
    TaskRunner(srv, log, maxConcurrent = 3, pollMs = 10).trigger("run", Seq.empty)
    val completed = waitForDone(log)
    assertEquals(completed.status, ExecStatus.FAILURE)
    assertEquals(completed.pid, None)
  }

  test("repl needs a terminal, so it only gets a warning") {
    val log = TaskExecutionLog(10)
    processRunner(javaProcess(sleepForever), log).trigger("repl", Seq.empty)
    val completed = waitForDone(log)
    assert(completed.output.contains("needs a terminal"), completed.output)
    assertEquals(completed.pid, None)
  }
}
