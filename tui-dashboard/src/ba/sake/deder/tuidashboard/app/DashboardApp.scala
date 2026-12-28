package ba.sake.deder.tuidashboard.app

import ba.sake.deder.tuidashboard.model.*
import layoutz.*

/** The dashboard gives the terminal to the processes of `run`, and continues from `state` when they end. */
case class HandOff(run: ApiExecEntry, state: DashboardState)

enum Msg {
  case Poll
  case Resized(size: Option[ScreenSize])
  // --- data from the server ---
  case ModulesResp(result: Either[String, Seq[ApiModule]])
  case TasksResp(result: Either[String, Seq[ApiTask]])
  case OverviewResp(result: Either[String, StatsOverview])
  case CurrentResp(result: Either[String, Seq[ApiRequestStatus]])
  case HistoryResp(result: Either[String, Seq[ApiHistoryEntry]])
  case TaskStatsResp(result: Either[String, Seq[ApiTaskAggregate]])
  case ErrorsResp(result: Either[String, Seq[ApiErrorSummaryEntry]])
  case ServerInfoResp(result: Either[String, ApiServerInfo])
  case RunsResp(result: Either[String, Seq[ApiExecEntry]])
  case RunTaskResp(result: Either[String, String])
  case CancelResp(result: Either[String, Boolean])
  case KeyPressed(key: Key)
}

/** @param serverStopped
  *   true once the Deder server has exited: the next poll quits the dashboard
  * @param initialState
  *   state to continue from, after the dashboard gave the terminal to a process
  * @param screenSize
  *   the current size of the terminal, if known
  */
class DashboardApp(
    api: DederApi,
    socketPath: String,
    pollMs: Int,
    serverStopped: () => Boolean = () => false,
    initialState: Option[DashboardState] = None,
    screenSize: () => Option[ScreenSize] = () => None
) extends LayoutzApp[DashboardState, Msg] {
  import Msg.*

  @volatile private var _handOff = Option.empty[HandOff]

  /** Set when the dashboard quit to let a run's processes use the terminal. */
  def handOff: Option[HandOff] = _handOff

  def init: (DashboardState, Cmd[Msg]) = {
    val state = initialState.getOrElse(DashboardState(serverUrl = socketPath))
    (state.copy(size = screenSize().getOrElse(state.size)), pollAll)
  }

  /** Runs `f` off the UI thread, its result becomes a message. */
  private def task[A](f: => A, toMsg: Either[String, A] => Msg): Cmd[Msg] = Cmd.task[A, Msg](f)(toMsg)

  /** Fetches everything the dashboard shows from the Deder Tooling Protocol. */
  private def pollAll: Cmd[Msg] = Cmd.batch(
    task(screenSize(), size => Resized(size.toOption.flatten)),
    task(api.modules(), ModulesResp.apply),
    task(api.tasks(), TasksResp.apply),
    task(api.overview(), OverviewResp.apply),
    task(api.currentRequests(), CurrentResp.apply),
    task(api.history(), HistoryResp.apply),
    task(api.taskAggregates(), TaskStatsResp.apply),
    task(api.errorSummary(), ErrorsResp.apply),
    task(api.serverInfo(), ServerInfoResp.apply),
    fetchRuns
  )

  private def fetchRuns: Cmd[Msg] = task(api.runs(), RunsResp.apply)

  def subscriptions(state: DashboardState): Sub[Msg] = Sub.batch(
    Sub.time.everyMs(pollMs.toLong, Poll),
    Sub.onKeyPress(key => Some(KeyPressed(key)))
  )

  def view(state: DashboardState): Element = Text(DashboardView.render(state))

  def update(msg: Msg, state: DashboardState): (DashboardState, Cmd[Msg]) = msg match {
    case Poll          => if serverStopped() then (state, Cmd.exit) else (state, pollAll)
    case Resized(size) => state.copy(size = size.getOrElse(state.size))

    case ModulesResp(result)   => fetched(state, "modules", result)((s, modules) => s.copy(modules = modules))
    case TasksResp(result)     => fetched(state, "tasks", result)((s, tasks) => s.copy(tasks = tasks))
    case CurrentResp(result)   => fetched(state, "live requests", result)((s, reqs) => s.copy(currentRequests = reqs))
    case HistoryResp(result)   => fetched(state, "history", result)((s, history) => s.copy(history = history))
    case ErrorsResp(result)    => fetched(state, "errors", result)((s, errors) => s.copy(errors = errors))
    case ServerInfoResp(result) => fetched(state, "server info", result)((s, info) => s.copy(serverInfo = Some(info)))
    case TaskStatsResp(result) =>
      fetched(state, "stats", result)((s, stats) => s.copy(taskStats = stats.sortBy(-_.totalTimeMs)))
    case OverviewResp(result) =>
      fetched(state, "overview", result) { (s, overview) =>
        val served = s.overview.map(previous => (overview.totalRequestsServed - previous.totalRequestsServed) max 0)
        s.copy(overview = Some(overview), requestCounts = (s.requestCounts ++ served).takeRight(60))
      }

    case RunsResp(result) =>
      val newState = fetched(state, "runs", result)((s, runs) => s.copy(runs = runs))
      // the oldest one first
      result.toOption.flatMap(_.findLast(_.status == DederApi.ProcessReady)) match {
        case Some(ready) =>
          // responses can still arrive while the UI loop is stopping
          if _handOff.isEmpty then _handOff = Some(HandOff(ready, newState))
          (newState, Cmd.exit)
        case None => newState
      }

    // the new run is the newest one: highlight it
    case RunTaskResp(Right(_))  => (state.copy(runId = None), fetchRuns)
    case RunTaskResp(Left(err)) => state.copy(actionError = Some(err))
    case CancelResp(Right(_))   => (state, fetchRuns)
    case CancelResp(Left(err))  => state.copy(actionError = Some(s"Could not cancel: $err"))

    case KeyPressed(key) => keyPressed(key, state.copy(actionError = None))
  }

  private def fetched[A](state: DashboardState, what: String, result: Either[String, A])(
      f: (DashboardState, A) => DashboardState
  ): DashboardState = result match {
    case Right(value) => f(state, value).copy(fetchErrors = state.fetchErrors - what)
    // some exceptions have no message
    case Left(err) => state.copy(fetchErrors = state.fetchErrors.updated(what, Option(err).getOrElse("failed")))
  }

  // ---- keys ----

  private def keyPressed(key: Key, state: DashboardState): (DashboardState, Cmd[Msg]) =
    if state.activeTab == Tab.Tasks && state.openedRun.isEmpty && state.filtering then filterKey(key, state)
    else
      key match {
        case Key.Char('q') | Key.Ctrl('C') => (state, Cmd.exit)
        case Key.Char(c) if c >= '1' && c < '1' + Tab.values.length =>
          state.copy(activeTab = Tab.fromOrdinal(c - '1'), scroll = 0)
        case Key.Up       => move(state, -1)
        case Key.Down     => move(state, 1)
        case Key.PageUp   => move(state, -DashboardView.pageSize(state))
        case Key.PageDown => move(state, DashboardView.pageSize(state))
        case Key.Home     => move(state, -ToTheEnd)
        case Key.End      => move(state, ToTheEnd)
        case _ =>
          state.activeTab match {
            case Tab.Tasks if state.openedRun.isDefined => outputKey(key, state)
            case Tab.Tasks                              => tasksKey(key, state)
            case Tab.History if key == Key.Char('s')    => state.copy(historySort = state.historySort.next, scroll = 0)
            case _                                      => state
          }
      }

  private def tasksKey(key: Key, state: DashboardState): (DashboardState, Cmd[Msg]) = key match {
    case Key.Tab | Key.Right                          => state.copy(pane = state.pane.next)
    case Key.Left                                     => state.copy(pane = state.pane.previous)
    case Key.Char('/') if state.pane != Pane.Runs     => withFilter(state, "").copy(filtering = true)
    case Key.Escape                                   => withFilter(state, "")
    case Key.Enter if state.pane == Pane.Runs         => state.copy(openRun = state.highlightedRun.map(r => OpenRun(r.execId)))
    case Key.Enter                                    => run(state)
    case Key.Char('c') if state.pane == Pane.Runs     => cancel(state, state.highlightedRun)
    case Key.Char(' ') if state.pane == Pane.Modules  => toggleModules(state, state.visibleModules.lift(state.moduleIndex).toSeq)
    case Key.Char('a') if state.pane == Pane.Modules  => toggleModules(state, state.visibleModules)
    case _                                            => state
  }

  private def outputKey(key: Key, state: DashboardState): (DashboardState, Cmd[Msg]) = key match {
    case Key.Escape    => state.copy(openRun = None)
    case Key.Char('c') => cancel(state, state.openedRun)
    case _             => state
  }

  private def filterKey(key: Key, state: DashboardState): (DashboardState, Cmd[Msg]) = key match {
    case Key.Char(c)   => withFilter(state, state.filter + c)
    case Key.Backspace => withFilter(state, state.filter.dropRight(1))
    case Key.Enter     => state.copy(filtering = false)
    case Key.Escape    => withFilter(state, "").copy(filtering = false)
    case Key.Tab       => state.copy(filtering = false, pane = state.pane.next)
    case Key.Up        => move(state, -1)
    case Key.Down      => move(state, 1)
    case _             => state
  }

  /** Changes the filter of the focused list. The first match is highlighted, if the highlighted item is not one. */
  private def withFilter(state: DashboardState, filter: String): DashboardState = state.pane match {
    case Pane.Tasks =>
      val filtered = state.copy(taskFilter = filter)
      if filtered.taskIndex >= 0 then filtered
      else filtered.copy(taskName = filtered.visibleTasks.headOption.map(_.name).getOrElse(state.taskName))
    case Pane.Modules => state.copy(moduleFilter = filter)
    case Pane.Runs    => state
  }

  private def run(state: DashboardState): (DashboardState, Cmd[Msg]) = state.runTarget match {
    case Right((taskName, moduleIds)) => (state, task(api.runTask(taskName, moduleIds), RunTaskResp.apply))
    case Left(reason)                 => state.copy(actionError = Some(reason))
  }

  private def cancel(state: DashboardState, run: Option[ApiExecEntry]): (DashboardState, Cmd[Msg]) =
    run.filter(_.isActive) match {
      case Some(r) => (state, task(api.cancel(r.execId), CancelResp.apply))
      case None    => state
    }

  /** Selects the modules, or deselects them if they all are selected. */
  private def toggleModules(state: DashboardState, modules: Seq[ApiModule]): DashboardState = {
    val ids = modules.map(_.id).toSet
    val selected = state.selectedModuleIds
    if state.task.exists(_.singleton) then state // runs on the highlighted module
    else state.copy(selectedModuleIds = if ids.subsetOf(selected) then selected -- ids else selected ++ ids)
  }

  private val ToTheEnd = 1_000_000

  /** Moves the highlight of the focused list, or scrolls. */
  private def move(state: DashboardState, delta: Int): DashboardState = {
    def moved[T](items: Seq[T], index: Int): Option[T] = items.lift((index + delta).min(items.size - 1).max(0))
    if state.activeTab != Tab.Tasks then
      // the content may have got shorter
      val current = state.scroll.min(DashboardView.maxScroll(state))
      state.copy(scroll = (current + delta).min(DashboardView.maxScroll(state)).max(0))
    else if state.openedRun.isDefined then {
      val top = (DashboardView.outputTop(state) + delta).max(0)
      val follow = top >= DashboardView.maxOutputTop(state)
      state.copy(openRun = state.openRun.map(_.copy(top = if follow then None else Some(top))))
    } else
      state.pane match {
        case Pane.Tasks =>
          state.copy(taskName = moved(state.visibleTasks, state.taskIndex).map(_.name).getOrElse(state.taskName))
        case Pane.Modules =>
          state.copy(moduleId = moved(state.visibleModules, state.moduleIndex).map(_.id).orElse(state.moduleId))
        case Pane.Runs =>
          // on the newest one, stay on the newest one
          state.copy(runId = moved(state.runs, state.runIndex).map(_.execId).filterNot(state.runs.headOption.map(_.execId).contains))
      }
  }
}
