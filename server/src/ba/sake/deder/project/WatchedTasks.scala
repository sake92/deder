package ba.sake.deder.project

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*

case class WatchedTaskData(
    ctx: RequestContext,
    taskInstance: TaskInstance,
    args: Seq[String],
    serverNotificationsLogger: ServerNotificationsLogger,
    useLastGood: Boolean,
    affectingSourceFileTasks: Set[TaskInstance],
    affectingConfigValueTasks: Set[TaskInstance],
    // paths the source tasks returned last time, by task instance id
    sourcePaths: ConcurrentHashMap[String, Set[os.Path]] =
      ConcurrentHashMap[String, Set[os.Path]]()
)

object WatchedTasks {

  /** Runs tasks for [[WatchedTasks]]. */
  trait Runner {

    /** Runs a task only to see if a watched task has to run again. The client gets no notifications of it: the rerun
      * shows the same ones, and a failed request would end the client's watch.
      */
    def check[T](
        watchedTask: WatchedTaskData,
        moduleId: String,
        task: Task[T, ?, ?]
    ): (res: T, changed: Boolean, fromCache: Boolean)

    /** Runs a watched task again. Blocking. */
    def rerun(watchedTask: WatchedTaskData): Unit
  }
}

/** The tasks that clients run in watch mode. Decides which ones to rerun when files or the config change. */
class WatchedTasks(runner: WatchedTasks.Runner) extends StrictLogging {

  private val lock = new AnyRef
  private var watchedTasks = Seq.empty[WatchedTaskData]

  // the errors the running watches were told about, None when there are none
  @volatile private var lastPluginsError = Option.empty[String]
  @volatile private var lastConfigError = Option.empty[String]

  /** Starts watching. Must be called before the first run of the task, so that a change during it causes a rerun. */
  def add(watchedTask: WatchedTaskData): Unit = {
    rememberSourcePaths(watchedTask)
    lock.synchronized { watchedTasks = watchedTasks.appended(watchedTask) }
  }

  def removeClient(clientId: String): Unit = {
    logger.debug(s"Removing watched tasks for client ${clientId}")
    lock.synchronized { watchedTasks = watchedTasks.filterNot(_.ctx.clientId == clientId) }
  }

  private def snapshot(): Seq[WatchedTaskData] = lock.synchronized { watchedTasks }

  /** Reruns the tasks affected by a config change.
    *
    * @param pluginsError
    *   plugins that didn't load. The watched tasks don't run without them, so tell the user why.
    */
  def configLoaded(pluginsError: Option[String]): Unit = {
    // the last thing a watch showed is an error, so run its tasks even if their config is the same as before it
    val hadConfigError = lastConfigError.nonEmpty
    lastConfigError = None
    val tasks = snapshot()
    val previousPluginsError = lastPluginsError
    lastPluginsError = pluginsError
    pluginsError match {
      case None => rerunConfigWatchedTasks(tasks, rerunAll = hadConfigError || previousPluginsError.nonEmpty)
      case Some(error) =>
        if hadConfigError || pluginsError != previousPluginsError then showError(tasks, error)
    }
  }

  /** The watched tasks don't run while the config has errors, so tell the user why. */
  def configFailed(error: String): Unit =
    if !lastConfigError.contains(error) then {
      lastConfigError = Some(error)
      showError(snapshot(), error)
    }

  /** Reruns the tasks that read one of the changed files. */
  def filesChanged(changedPaths: Set[os.Path]): Unit = {
    snapshot().foreach { watchedTask =>
      val affected = isAffected(watchedTask, sourceTasksOf(watchedTask)) { taskInstance =>
        val previous = watchedTask.sourcePaths.getOrDefault(taskInstance.id, Set.empty)
        // a deleted file is only in the previous paths, a new one only in the current ones
        val paths = previous ++ updateSourcePaths(watchedTask, taskInstance)
        changedPaths.exists(changedPath => paths.exists(changedPath.startsWith))
      }
      if affected then rerunWatchedTask(watchedTask)
    }
  }

  private def sourceTasksOf(watchedTask: WatchedTaskData): Set[TaskInstance] = {
    // the watched task itself may be a source task!
    val watchedTaskAsSourceTasks = watchedTask.taskInstance.task match {
      case _: SourceFilesTask => Set(watchedTask.taskInstance)
      case _: SourceFileTask  => Set(watchedTask.taskInstance)
      case _                  => Set.empty
    }
    watchedTaskAsSourceTasks ++ watchedTask.affectingSourceFileTasks
  }

  /** Remembers the current paths of a source task, and returns them. */
  private def updateSourcePaths(watchedTask: WatchedTaskData, taskInstance: TaskInstance): Set[os.Path] = {
    val paths = taskInstance.task match {
      case sourceFilesTask: SourceFilesTask =>
        runner.check(watchedTask, taskInstance.moduleId, sourceFilesTask).res.map(_.absPath).toSet
      case sourceFileTask: SourceFileTask =>
        Set(runner.check(watchedTask, taskInstance.moduleId, sourceFileTask).res.absPath)
      case _ => Set.empty[os.Path]
    }
    watchedTask.sourcePaths.put(taskInstance.id, paths)
    paths
  }

  /** Remembers the paths a watched task reads, to notice when one of them is deleted. */
  private def rememberSourcePaths(watchedTask: WatchedTaskData): Unit =
    sourceTasksOf(watchedTask).foreach { taskInstance =>
      try updateSourcePaths(watchedTask, taskInstance)
      catch
        // the watched task fails too, and shows the error
        case NonFatal(e) => logger.debug(s"Reading the paths of ${taskInstance.id} failed: ${e.getMessage}")
    }

  /** Whether one of the tasks that a watched task depends on changed. A failed one counts as changed: the watched task
    * then runs, fails too and shows the error to the user.
    */
  private def isAffected(watchedTask: WatchedTaskData, tasksToCheck: Set[TaskInstance])(
      changed: TaskInstance => Boolean
  ): Boolean = {
    logger.debug(s"Checking if watched task is affected: ${watchedTask.taskInstance} by ${tasksToCheck}")
    // checks all of them, as a check also remembers the current source paths
    tasksToCheck.toSeq.map { taskInstance =>
      try changed(taskInstance)
      catch
        case NonFatal(e) =>
          logger.debug(s"Checking ${taskInstance.id} failed, rerunning ${watchedTask.taskInstance.id}: ${e.getMessage}")
          true
    }.contains(true)
  }

  /** Runs a watched task again, in the background. */
  private def rerunWatchedTask(watchedTask: WatchedTaskData): Unit = {
    val ctx = watchedTask.ctx.copy(requestId = UUID.randomUUID().toString)
    Thread
      .ofVirtual()
      .start(ProjectContext.runnable {
        try
          RequestContext.current.supervisedWhere(ctx) {
            watchedTask.serverNotificationsLogger.add(
              ServerNotification.logInfo(
                s"⌚ Executing ${watchedTask.taskInstance.id} in watch mode...",
                watchedTask.taskInstance.moduleId
              )
            )
            runner.rerun(watchedTask)
          }
        catch
          case NonFatal(e) =>
            logger.warn(s"Watch rerun for ${watchedTask.taskInstance.id} failed: ${e.getMessage}")
      })
  }

  /** Shows an error once per client, it can watch many modules. */
  private def showError(tasks: Seq[WatchedTaskData], message: String): Unit =
    tasks.map(_.serverNotificationsLogger).distinct.foreach {
      _.add(ServerNotification.logError(message, source = Some("server-cli")))
    }

  private def rerunConfigWatchedTasks(tasks: Seq[WatchedTaskData], rerunAll: Boolean): Unit =
    tasks.foreach { watchedTask =>
      // the watched task itself may be a config value task!
      val watchedTaskAffected = watchedTask.taskInstance.task match {
        case _: ConfigValueTask[?] => Set(watchedTask.taskInstance)
        case _: SourceFilesTask    => Set(watchedTask.taskInstance) // source tasks usually depend on config values
        case _: SourceFileTask     => Set(watchedTask.taskInstance)
        case _                     => Set.empty
      }
      val taskInstancesToCheck = watchedTaskAffected ++ watchedTask.affectingConfigValueTasks
      val affected = rerunAll || isAffected(watchedTask, taskInstancesToCheck) { taskInstance =>
        taskInstance.task match {
          case configValueTask: ConfigValueTask[?] =>
            runner.check(watchedTask, taskInstance.moduleId, configValueTask).changed
          case _ => true // the watched source task
        }
      }
      if affected then {
        rememberSourcePaths(watchedTask) // the config can have other input directories now
        rerunWatchedTask(watchedTask)
      }
    }
}
