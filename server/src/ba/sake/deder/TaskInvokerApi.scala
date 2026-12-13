package ba.sake.deder

/** Dynamic task invocation API, used by server-side tools such as dashboards. They can trigger builds by task name at runtime,
  * the same way `deder exec` does from the CLI. Blocking call — returns when all tasks complete.
  */
trait TaskInvokerApi {
  def invoke(
      taskName: String,
      moduleIds: Seq[String],
      args: Seq[String],
      onNotification: ServerNotification => Unit
  ): TaskInvokeResult
}
