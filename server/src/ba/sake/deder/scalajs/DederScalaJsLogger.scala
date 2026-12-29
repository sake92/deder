package ba.sake.deder.scalajs

import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.scalajs.workerapi.JsLogger

class DederScalaJsLogger(
    notifications: ServerNotificationsLogger,
    moduleId: String
) extends JsLogger {
  def error(msg: String): Unit =
    notifications.add(ServerNotification.logError(msg, Some(moduleId), source = Some("scalajs")))

  def warn(msg: String): Unit =
    notifications.add(ServerNotification.logWarning(msg, Some(moduleId), source = Some("scalajs")))

  def info(msg: String): Unit =
    notifications.add(ServerNotification.logInfo(msg, Some(moduleId), source = Some("scalajs")))

  def debug(msg: String): Unit =
    notifications.add(ServerNotification.logDebug(msg, Some(moduleId), source = Some("scalajs")))

  def trace(t: Throwable): Unit =
    notifications.add(ServerNotification.logTrace(t.getMessage, Some(moduleId), source = Some("scalajs")))

  def stdout(line: String): Unit = info(line)

  def stderr(line: String): Unit = error(line)
}
