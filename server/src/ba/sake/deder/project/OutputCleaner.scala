package ba.sake.deder.project

import java.util.concurrent.TimeUnit
import scala.collection.mutable.ArrayBuffer
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.WildcardUtils
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*

/** Deletes task outputs in `.deder/out`, for `deder clean`. Holds the locks of the tasks meanwhile.
  *
  * The methods return whether everything was cleaned. The user sees progress and errors through `onOutput`.
  */
class OutputCleaner(taskLockTimeoutSeconds: Int) extends StrictLogging {

  private case class Target(moduleId: String, dir: os.Path, label: String)

  def cleanModules(state: DederProjectStateData, moduleSelectors: Seq[String], onOutput: String => Unit): Boolean =
    selectModules(state, moduleSelectors) match {
      case Left(error) => fail(error, onOutput)
      case Right(moduleIds) =>
        val taskInstances = moduleIds.flatMap(state.tasksResolver.taskInstancesPerModule.get).flatten
        val targets = moduleIds.map(id => Target(id, outDir / id, id))
        withLocks(taskInstances)(clean(targets, "module", onOutput))
    }

  def cleanTasks(
      state: DederProjectStateData,
      moduleSelectors: Seq[String],
      taskPattern: String,
      onOutput: String => Unit
  ): Boolean = {
    val selected = selectModules(state, moduleSelectors).flatMap { moduleIds =>
      state.executionPlanner.getTaskInstancesMatching(moduleIds, taskPattern).left.map { recommendations =>
        if recommendations.isEmpty then s"✗ No '$taskPattern' tasks found"
        else s"✗ No '$taskPattern' tasks found, did you mean: ${recommendations.mkString(", ")} ?"
      }
    }
    selected match {
      case Left(error) => fail(error, onOutput)
      case Right(taskInstances) =>
        val targets = taskInstances.map { (moduleId, taskInstance) =>
          val taskName = taskInstance.task.name
          Target(moduleId, outDir / moduleId / taskName, s"task '$taskName' on $moduleId")
        }
        withLocks(taskInstances.map(_._2))(clean(targets, "task", onOutput))
    }
  }

  private def outDir: os.Path = DederGlobals.projectRootDir / ".deder/out"

  private def fail(error: String, onOutput: String => Unit): Boolean = {
    onOutput(error)
    logger.error(error)
    false
  }

  private def selectModules(state: DederProjectStateData, moduleSelectors: Seq[String]): Either[String, Seq[String]] = {
    val allModuleIds = state.tasksResolver.allModules.map(_.id)
    if moduleSelectors.isEmpty then Right(allModuleIds)
    else
      WildcardUtils.getMatchesOrRecommendations(allModuleIds, moduleSelectors).left.map { recommendations =>
        if recommendations.isEmpty then s"✗ No modules found for selectors: ${moduleSelectors.mkString(", ")}"
        else s"✗ No modules found, did you mean: ${recommendations.mkString(", ")} ?"
      }
  }

  private def withLocks[T](taskInstances: Seq[TaskInstance])(f: => T): T = {
    val acquired = ArrayBuffer.empty[TaskInstance]
    try {
      // the same order as requests take them in, otherwise they could deadlock
      taskInstances.sortBy(_.id).foreach { taskInstance =>
        if taskLockTimeoutSeconds > 0 then {
          if !taskInstance.lock.tryLock(taskLockTimeoutSeconds.toLong, TimeUnit.SECONDS) then
            throw TaskLockTimeoutException(
              s"Timed out waiting for lock on task '${taskInstance.id}' while cleaning after ${taskLockTimeoutSeconds}s. " +
                s"The lock is held by another in-flight request."
            )
        } else taskInstance.lock.lock()
        acquired += taskInstance
      }
      f
    } finally acquired.reverse.foreach(_.lock.unlock())
  }

  private def clean(targets: Seq[Target], item: String, onOutput: String => Unit): Boolean = {
    var successes = 0
    var failures = 0
    var totalBytes = 0L
    targets.foreach { target =>
      try {
        val estimatedSize = DederCleaner.scanSize(target.dir)
        onOutput(s"Cleaning ${target.label} (${DederCleaner.humanReadable(estimatedSize)})...")
        totalBytes += DederCleaner.cleanDir(target.dir)
        successes += 1
      } catch {
        case NonFatal(e) =>
          onOutput(s"  ✗ ${target.moduleId}: ${e.getMessage}")
          failures += 1
      }
    }
    onOutput(DederCleaner.summary(successes, failures, totalBytes, item))
    failures == 0
  }
}
