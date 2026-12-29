package ba.sake.deder.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/** Source of [[TaskInstance.lock]]s, keyed by task instance id (`module.task`).
  *
  * Not an extra locking layer: requests still lock their task subgraph via `TaskInstance.lock`, in id order. This only
  * makes sure the same id always maps to the same lock object.
  *
  * Owned by [[DederProjectState]] and shared across project reloads: a reload builds new [[TaskInstance]]s, and they
  * must reuse the locks held by in-flight requests, otherwise a new request could run the same task concurrently with
  * an old one (both writing to `.deder/out/<module>/<task>/`).
  *
  * Entries are never removed; there is one small lock per task instance id ever seen by this server.
  */
class TaskLockRegistry {
  private val locks = new ConcurrentHashMap[String, ReentrantLock]()

  def forId(taskInstanceId: String): ReentrantLock =
    locks.computeIfAbsent(taskInstanceId, _ => new ReentrantLock())
}
