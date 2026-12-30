package ba.sake.deder.scalanative

import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.scalanative.workerapi.NativeLogger

class DederScalaNativeLogger(
    notifications: ServerNotificationsLogger,
    moduleId: String
) extends NativeLogger {
  def trace(t: Throwable): Unit =
    notifications.add(ServerNotification.logTrace(t.getMessage, Some(moduleId), source = Some("scalanative")))

  def debug(msg: String): Unit =
    notifications.add(ServerNotification.logDebug(msg, Some(moduleId), source = Some("scalanative")))

  def info(msg: String): Unit =
    notifications.add(ServerNotification.logInfo(msg, Some(moduleId), source = Some("scalanative")))

  def warn(msg: String): Unit =
    notifications.add(ServerNotification.logWarning(msg, Some(moduleId), source = Some("scalanative")))

  def error(msg: String): Unit =
    notifications.add(ServerNotification.logError(msg, Some(moduleId), source = Some("scalanative")))
}

/** The linker logs its whole configuration and every phase as info. */
class ScalaNativeLinkLogger(notifications: ServerNotificationsLogger, moduleId: String)
    extends DederScalaNativeLogger(notifications, moduleId) {
  override def info(msg: String): Unit = debug(msg)
}
