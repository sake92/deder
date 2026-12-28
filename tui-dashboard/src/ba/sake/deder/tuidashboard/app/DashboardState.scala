package ba.sake.deder.tuidashboard.app

import ba.sake.deder.tuidashboard.model.*

enum Tab(val title: String) {
  case Tasks extends Tab("Tasks")
  case Live extends Tab("Live")
  case History extends Tab("History")
  case Stats extends Tab("Stats")
  case Server extends Tab("Server")
}

enum SortOrder(val label: String) {
  case Newest extends SortOrder("newest")
  case Oldest extends SortOrder("oldest")
  case Longest extends SortOrder("longest")
  case Shortest extends SortOrder("shortest")

  def next: SortOrder = SortOrder.fromOrdinal((ordinal + 1) % SortOrder.values.length)
}

/** The parts of the Tasks tab, one of them has the focus. */
enum Pane {
  case Tasks, Modules, Runs

  def next: Pane = Pane.fromOrdinal((ordinal + 1) % Pane.values.length)
  def previous: Pane = Pane.fromOrdinal((ordinal + Pane.values.length - 1) % Pane.values.length)
}

/** The run whose output is shown.
  *
  * @param top
  *   first visible line, None to follow the end of the output
  */
case class OpenRun(execId: String, top: Option[Int] = None)

/** Highlighted items are kept by name and not by position: lists change while the dashboard is open. */
case class DashboardState(
    size: ScreenSize = ScreenSize.Default,
    activeTab: Tab = Tab.Tasks,
    // --- data from the server ---
    modules: Seq[ApiModule] = Seq.empty,
    tasks: Seq[ApiTask] = Seq.empty,
    overview: Option[StatsOverview] = None,
    currentRequests: Seq[ApiRequestStatus] = Seq.empty,
    history: Seq[ApiHistoryEntry] = Seq.empty,
    taskStats: Seq[ApiTaskAggregate] = Seq.empty,
    errors: Seq[ApiErrorSummaryEntry] = Seq.empty,
    serverInfo: Option[ApiServerInfo] = None,
    serverUrl: String = ".deder/server-tooling.sock",
    runs: Seq[ApiExecEntry] = Seq.empty,
    /** Requests served between polls. */
    requestCounts: Seq[Long] = Seq.empty,
    /** What could not be fetched, until it can be. */
    fetchErrors: Map[String, String] = Map.empty,
    /** Why the last action failed, until the next key press. */
    actionError: Option[String] = None,
    // --- Tasks tab ---
    pane: Pane = Pane.Tasks,
    taskName: String = "compile",
    taskFilter: String = "",
    moduleId: Option[String] = None,
    moduleFilter: String = "",
    /** Typing goes to the filter of the focused list. */
    filtering: Boolean = false,
    selectedModuleIds: Set[String] = Set.empty,
    /** None is the newest one. */
    runId: Option[String] = None,
    openRun: Option[OpenRun] = None,
    // --- other tabs ---
    scroll: Int = 0,
    historySort: SortOrder = SortOrder.Newest
) {
  def task: Option[ApiTask] = tasks.find(_.name == taskName)

  def visibleTasks: Seq[ApiTask] = tasks.filter(t => matches(t.name, taskFilter))
  def taskIndex: Int = visibleTasks.indexWhere(_.name == taskName)

  /** Modules that have the highlighted task. */
  def supportedModules: Seq[ApiModule] = modules.filter(m => task.forall(_.supports(m)))
  def visibleModules: Seq[ApiModule] = supportedModules.filter(m => matches(m.id, moduleFilter))
  def moduleIndex: Int = visibleModules.indexWhere(m => moduleId.contains(m.id)) max 0

  def runIndex: Int = runs.indexWhere(r => runId.contains(r.execId)) max 0
  def highlightedRun: Option[ApiExecEntry] = runs.lift(runIndex)
  def openedRun: Option[ApiExecEntry] = openRun.flatMap(open => runs.find(_.execId == open.execId))

  def filter: String = pane match {
    case Pane.Tasks   => taskFilter
    case Pane.Modules => moduleFilter
    case Pane.Runs    => ""
  }

  /** The highlighted task, and the modules to run it on (empty for all), or why it can't run. */
  def runTarget: Either[String, (String, Seq[String])] = {
    val supported = supportedModules.map(_.id)
    task match {
      case None                                        => Left("No task selected")
      case Some(_) if taskIndex < 0                    => Left("No task selected")
      case Some(t) if supported.isEmpty                => Left(s"No module has the task ${t.name}")
      case Some(t) if t.singleton                      =>
        visibleModules.lift(moduleIndex).map(m => (t.name, Seq(m.id))).toRight("No module selected")
      case Some(t) if selectedModuleIds.isEmpty        => Right((t.name, Seq.empty))
      case Some(t) =>
        val selected = supported.filter(selectedModuleIds)
        if selected.isEmpty then Left(s"No selected module has the task ${t.name}") else Right((t.name, selected))
    }
  }

  private def matches(name: String, filter: String): Boolean = name.toLowerCase.contains(filter.toLowerCase)
}
