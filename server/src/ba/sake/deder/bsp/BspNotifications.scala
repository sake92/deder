package ba.sake.deder.bsp

import java.util.UUID
import ch.epfl.scala.bsp4j.*
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

/** Forwards what the server reports while it runs tasks to a BSP client.
  *
  * @param client
  *   a function, because the client is known only after the connection is set up
  */
private[bsp] class BspNotifications(client: () => BuildClient, targetIdOf: String => Option[BuildTargetIdentifier]) {

  // fresh one for each BSP request!
  def logger(
      originId: Option[String] = None,
      taskId: Option[TaskId] = None,
      moduleId: Option[String] = None
  ): ServerNotificationsLogger = {
    // required by the protocol, also when a compile was triggered by another request
    val notificationTaskId = taskId.getOrElse(TaskId(s"task-${UUID.randomUUID}"))
    ServerNotificationsLogger { sn =>
      sn match {
        case n: ServerNotification.Log =>
          // Forward non-zinc errors and warnings to BSP client.
          // Zinc compile log spam is suppressed — compile diagnostics are sent separately.
          if n.source != Some("zinc") then {
            n.level match
              case ServerNotification.LogLevel.ERROR =>
                client().onBuildShowMessage(new ShowMessageParams(MessageType.ERROR, n.message))
              case ServerNotification.LogLevel.WARNING =>
                client().onBuildShowMessage(new ShowMessageParams(MessageType.WARNING, n.message))
              case _ => // info/debug/trace not forwarded
          }
        case cs: ServerNotification.CompileStarted =>
          // dont send notification if compile was triggered transitively by another task
          // e.g. mainClasses -> compile
          // or for dependent modules, we only care about the module being compiled directly!
          val targetId = targetIdOf(cs.moduleId)
          val isRelevantCompileNotification = moduleId.contains(cs.moduleId)
          if isRelevantCompileNotification then {
            val taskStartParams = TaskStartParams(notificationTaskId)
            taskStartParams.setEventTime(System.currentTimeMillis())
            taskStartParams.setOriginId(originId.orNull)
            taskStartParams.setMessage(s"Compiling ${cs.moduleId} ...")
            taskStartParams.setDataKind(TaskStartDataKind.COMPILE_TASK)
            taskStartParams.setData(new CompileTask(targetId.orNull))
            client().onBuildTaskStart(taskStartParams)
            // Diagnostics are published in bulk by BspDiagnostics at compilation end.
            // No per-file reset needed here — BspDiagnostics sends reset=true per file.
          }
        case tp: ServerNotification.TaskProgress =>
          val targetId = targetIdOf(tp.moduleId)
          val isRelevantCompileNotification = moduleId.contains(tp.moduleId)
          if isRelevantCompileNotification then {
            val params = TaskProgressParams(notificationTaskId)
            params.setOriginId(originId.orNull)
            params.setEventTime(System.currentTimeMillis())
            params.setDataKind("compile-progress")
            params.setData(new CompileTask(targetId.orNull))
            params.setProgress(tp.progress)
            params.setTotal(tp.total)
            val percentage = tp.progress.toDouble / tp.total.toDouble * 100
            params.setMessage(f"${tp.moduleId}.${tp.taskName}: ${percentage}%.2f%%")
            client().onBuildTaskProgress(params)
          }
        case cd: ServerNotification.CompileDiagnostic =>
          // Issues are rendered in bulk by BspDiagnostics at compilation end, so no need to spam the client with popups.
          // But an error without a file, e.g. of a wrong compiler option, can't be shown there.
          val isWithoutFile = cd.problem.position.sourceFile.isEmpty
          if moduleId.contains(cd.moduleId) && isWithoutFile && cd.problem.severity == xsbti.Severity.Error then
            client().onBuildShowMessage(
              new ShowMessageParams(MessageType.ERROR, s"[${cd.moduleId}] ${cd.problem.message}")
            )
        case cf: ServerNotification.CompileFinished =>
          val targetId = targetIdOf(cf.moduleId)
          val isRelevantCompileNotification = moduleId.contains(cf.moduleId)
          if isRelevantCompileNotification then {
            val status = if cf.errors == 0 then StatusCode.OK else StatusCode.ERROR
            val taskFinishParams = TaskFinishParams(notificationTaskId, status)
            taskFinishParams.setEventTime(System.currentTimeMillis())
            taskFinishParams.setOriginId(originId.orNull)
            taskFinishParams.setMessage(s"Finished compiling ${cf.moduleId}")
            taskFinishParams.setDataKind(TaskFinishDataKind.COMPILE_REPORT)
            taskFinishParams.setData(new CompileReport(targetId.orNull, cf.errors, cf.warnings))
            client().onBuildTaskFinish(taskFinishParams)
          }
        case cf: ServerNotification.CompileFailed =>
          val targetId = targetIdOf(cf.moduleId)
          val isRelevantCompileNotification = moduleId.contains(cf.moduleId)
          if isRelevantCompileNotification then {
            val taskFinishParams = TaskFinishParams(notificationTaskId, StatusCode.ERROR)
            taskFinishParams.setEventTime(System.currentTimeMillis())
            taskFinishParams.setOriginId(originId.orNull)
            taskFinishParams.setMessage(s"Finished compiling ${cf.moduleId}")
            taskFinishParams.setDataKind(TaskFinishDataKind.COMPILE_REPORT)
            taskFinishParams.setData(new CompileReport(targetId.orNull, cf.errors, cf.warnings))
            client().onBuildTaskFinish(taskFinishParams)
          }
        case n: ServerNotification.RequestFinished => // do nothing
        case n: ServerNotification.Output          => // do nothing
        case n: ServerNotification.RunSubprocess   => // do nothing
      }
    }
  }
}
