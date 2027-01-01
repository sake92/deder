package ba.sake.deder.tasks

import scala.collection.mutable
import ba.sake.deder.core.*

/** Pipelining: tasks that start before the same task of the modules they depend on is done, with its early result.
  *
  * Such a task may finish before its dependencies. Its outcome `O` is then held until they are done, because the tasks
  * after it need the complete results of all of them.
  *
  * Not thread-safe: only the scheduling thread of [[TasksExecutor]] uses it.
  */
private[tasks] class EarlyStarts[O <: AnyRef](dependenciesOf: TaskInstance => Seq[TaskInstance]) {

  // of tasks that aren't recorded yet, by task instance id
  private var earlyResults = Map.empty[String, TaskResult[?]]
  private val started = mutable.Set.empty[String]
  private var held = Vector.empty[O]

  def results: Map[String, TaskResult[?]] = earlyResults

  def addResult(ti: TaskInstance, result: TaskResult[?]): Unit =
    earlyResults = earlyResults.updated(ti.id, result)

  /** Its complete result, or its failure, replaces the early one. */
  def removeResult(ti: TaskInstance): Unit =
    earlyResults -= ti.id

  def hasStarted(ti: TaskInstance): Boolean = started(ti.id)

  /** Marks the task as started if it can start now: its dependencies are done, except some with an early result.
    *
    * @param directDepResults
    *   complete results of the task's direct dependencies, evaluated only when those exist
    */
  def tryStart(ti: TaskInstance, isDone: TaskInstance => Boolean, directDepResults: => Seq[TaskResult[?]]): Boolean =
    if earlyResults.isEmpty || hasStarted(ti) then false
    else {
      val notDone = dependenciesOf(ti).filterNot(isDone)
      val canStart = notDone.nonEmpty &&
        notDone.forall(d => d.module != ti.module && d.task.name == ti.task.name && earlyResults.contains(d.id)) &&
        ti.task.canStartEarlyUnsafe(directDepResults, notDone.map(d => earlyResults(d.id)))
      if canStart then started += ti.id
      canStart
    }

  /** Records the outcome once the task's dependencies are done, and then the held ones that were waiting for it. */
  def recordWhenReady(outcome: O, isReady: O => Boolean)(record: O => Unit): Unit = {
    held = held.appended(outcome)
    var next = held.find(isReady)
    while next.isDefined do {
      val ready = next.get
      held = held.filterNot(_ eq ready)
      record(ready)
      next = held.find(isReady)
    }
  }
}
