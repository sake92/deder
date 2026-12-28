package ba.sake.deder.webdashboard.server

import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The processes that tasks like `run` asked for. They are children of the dashboard, so it has to [[close]] them when it
  * exits, or they would keep running (and hold their ports) with nobody to stop them.
  */
class TaskProcesses(stopGraceMs: Long = 5000):
  private val lock = new Object()
  private var running = Map.empty[Seq[String], TaskProcess]
  private var closed = false

  /** Starts the command in the current directory, the project root. If the same command is still running it is stopped
    * first: a second copy of an app usually only fails with "address already in use".
    */
  def start(command: Seq[String], env: Map[String, String], onOutput: String => Unit): TaskProcess = lock.synchronized {
    running.get(command).foreach { old =>
      if old.isAlive then onOutput(s"[INFO] Stopping the previous process ${old.pid}\n")
      old.stop(stopGraceMs)
    }
    if closed then throw IllegalStateException("The dashboard is shutting down")
    val builder = new ProcessBuilder(command*).redirectErrorStream(true)
    builder.environment().putAll(env.asJava)
    val process = TaskProcess(builder.start(), onOutput)
    running = running.filter((_, p) => p.isAlive).updated(command, process)
    process
  }

  /** Stops a process, forcibly if it ignores the request. Blocks until it is gone. */
  def stop(process: TaskProcess): Unit = process.stop(stopGraceMs)

  /** Stops all processes, no more can be started. The CLI kills the dashboard 2 seconds after asking it to exit, so the
    * grace period has to be shorter than that.
    */
  def close(graceMs: Long = 1500): Unit = lock.synchronized {
    closed = true
    val processes = running.values.toSeq
    processes.foreach(_.markStopped())
    TaskProcess.stopAll(processes.flatMap(_.handles), graceMs)
  }

/** A running process, whose stdout and stderr are passed to `onOutput` as they arrive (not in whole lines, so prompts are
  * seen too). Its stdin stays open but empty: apps that wait for ENTER to exit keep running.
  */
class TaskProcess private[server] (process: Process, onOutput: String => Unit):
  @volatile private var stopRequested = false

  private val outputReader = Thread.ofVirtual().name(s"process-output-${process.pid}").start { () =>
    // the encoding Java apps use for stdout when it is not a terminal
    val charset = Option(System.getProperty("native.encoding")).fold(Charset.defaultCharset())(Charset.forName(_))
    val reader = InputStreamReader(process.getInputStream, charset)
    val buffer = new Array[Char](8192)
    // reading fails if the process is killed
    Try(Iterator.continually(reader.read(buffer)).takeWhile(_ >= 0).foreach(n => onOutput(String(buffer, 0, n))))
  }

  def pid: Long = process.pid

  def isAlive: Boolean = process.isAlive

  /** Whether it was stopped by us, not by itself. */
  def isStopped: Boolean = stopRequested

  /** Waits for the process to exit, and returns its exit code if it did. */
  def waitFor(timeoutMs: Long): Option[Int] =
    Option.when(process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
      // the rest of the output; bounded, because a child it left behind may keep the pipe open
      outputReader.join(1000)
      process.exitValue()
    }

  private[server] def markStopped(): Unit = if process.isAlive then stopRequested = true

  private[server] def handles: Seq[ProcessHandle] =
    Seq(process.toHandle) ++ process.descendants().iterator().asScala.toSeq

  private[server] def stop(graceMs: Long): Unit =
    markStopped()
    TaskProcess.stopAll(handles, graceMs)

object TaskProcess:
  private[server] def stopAll(handles: Seq[ProcessHandle], graceMs: Long): Unit =
    handles.foreach(_.destroy())
    awaitExit(handles, graceMs)
    val stubborn = handles.filter(_.isAlive)
    stubborn.foreach(_.destroyForcibly())
    awaitExit(stubborn, 500)

  private def awaitExit(handles: Seq[ProcessHandle], timeoutMs: Long): Unit =
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    handles.foreach { h =>
      Try(h.onExit().get((deadline - System.nanoTime()).max(0), TimeUnit.NANOSECONDS))
    }
