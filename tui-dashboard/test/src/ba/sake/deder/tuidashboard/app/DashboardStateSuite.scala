package ba.sake.deder.tuidashboard.app

import ba.sake.deder.tuidashboard.model.*
import layoutz.{Cmd, Key}
import munit.FunSuite
import Msg.*

class DashboardStateSuite extends FunSuite {

  private val compile = ApiTask("compile")
  private val run = ApiTask("run", singleton = true)
  private val test = ApiTask("test", supportedModuleTypes = Seq("scala-test"))
  private val core = ApiModule("core", "scala", 0)
  private val coreTest = ApiModule("core-test", "scala-test", 1)
  private val web = ApiModule("web", "scala", 1)
  private val project = DashboardState(tasks = Seq(compile, run, test), modules = Seq(core, coreTest, web))

  private def newApp(initialState: Option[DashboardState] = None, serverStopped: () => Boolean = () => false) =
    DashboardApp(DederApi(java.nio.file.Path.of("unused.sock")), "unused.sock", 1000, serverStopped, initialState)

  private def exec(id: String, status: String = "SUCCESS", output: String = "") =
    ApiExecEntry(id, "compile", Seq("core"), 0, Some(1), status, output, None)

  private def press(state: DashboardState, keys: Key*): DashboardState =
    keys.foldLeft(state)((s, key) => newApp().update(KeyPressed(key), s)._1)

  private def typed(text: String): Seq[Key] = text.map(Key.Char(_))

  // ---- data from the server ----

  test("a fetch error is shown until the same data is fetched") {
    val (failed, _) = newApp().update(OverviewResp(Left("connection refused")), project)
    assert(DashboardView.render(failed).contains("overview: connection refused"))
    val (stillFailed, _) = newApp().update(ModulesResp(Right(Seq(core))), failed)
    assertEquals(stillFailed.fetchErrors, Map("overview" -> "connection refused"))
    val (ok, _) = newApp().update(OverviewResp(Right(StatsOverview(1, 0, 1))), stillFailed)
    assertEquals(ok.fetchErrors, Map.empty)
  }

  test("an action error stays until the next key") {
    val (failed, _) = newApp().update(RunTaskResp(Left("unknown task")), project)
    val (polled, _) = newApp().update(ModulesResp(Right(Seq(core))), failed)
    assertEquals(polled.actionError, Some("unknown task"))
    assertEquals(press(polled, Key.Down).actionError, None)
  }

  test("activity counts the requests served between polls") {
    val states = Seq(10L, 12L, 15L).scanLeft(project)((s, served) =>
      newApp().update(OverviewResp(Right(StatsOverview(served, 0, 1))), s)._1
    )
    assertEquals(states.last.requestCounts, Seq(2L, 3L))
  }

  test("Poll quits once the server has stopped") {
    var stopped = false
    val app = newApp(serverStopped = () => stopped)
    assertNotEquals(app.update(Poll, project)._2, Cmd.exit[Msg])
    stopped = true
    assertEquals(app.update(Poll, project)._2, Cmd.exit[Msg])
  }

  // ---- what Enter runs ----

  test("a task runs on all modules when none is selected") {
    assertEquals(project.runTarget, Right(("compile", Seq.empty)))
  }

  test("a task runs on the selected modules that have it") {
    val state = project.copy(selectedModuleIds = Set("core", "core-test"))
    assertEquals(state.runTarget, Right(("compile", Seq("core", "core-test"))))
    assertEquals(state.copy(taskName = "test").runTarget, Right(("test", Seq("core-test"))))
  }

  test("a task doesn't run on all modules when no selected module has it") {
    val state = project.copy(taskName = "test", selectedModuleIds = Set("core"))
    assert(state.runTarget.isLeft)
    val (failed, cmd) = newApp().update(KeyPressed(Key.Enter), state)
    assertEquals(cmd, Cmd.none[Msg])
    assert(failed.actionError.isDefined)
  }

  test("a singleton task runs on the highlighted module") {
    val state = project.copy(taskName = "run", selectedModuleIds = Set("core", "core-test"), moduleId = Some("web"))
    assertEquals(state.runTarget, Right(("run", Seq("web"))))
  }

  test("nothing runs when the filter matches no task") {
    val state = press(project, typed("/nope")*)
    assert(state.runTarget.isLeft)
  }

  // ---- keys of the Tasks tab ----

  test("only modules that have the task are listed") {
    assertEquals(project.copy(taskName = "test").visibleModules, Seq(coreTest))
  }

  test("typing in a filter doesn't trigger shortcuts, and highlights the first match") {
    val state = press(project, typed("/tes")*)
    assertEquals((state.taskFilter, state.taskName, state.filtering), ("tes", "test", true))
    val (quitTyped, cmd) = newApp().update(KeyPressed(Key.Char('q')), state)
    assertEquals(quitTyped.taskFilter, "tesq")
    assertEquals(cmd, Cmd.none[Msg])
  }

  test("Enter keeps the filter, Escape clears it, / starts a new one") {
    val done = press(project, typed("/run") ++ Seq(Key.Enter)*)
    assertEquals((done.taskFilter, done.filtering), ("run", false))
    assertEquals(press(done, Key.Escape).taskFilter, "")
    assertEquals(press(done, typed("/te")*).taskFilter, "te")
  }

  test("Tab and arrows move between the lists") {
    assertEquals(press(project, Key.Tab).pane, Pane.Modules)
    assertEquals(press(project, Key.Tab, Key.Tab, Key.Tab).pane, Pane.Tasks)
    assertEquals(press(project, Key.Left).pane, Pane.Runs)
  }

  test("moving stops at both ends of a list") {
    assertEquals(press(project, Key.Up).taskName, "compile")
    assertEquals(press(project, Key.Down, Key.Down, Key.Down).taskName, "test")
    assertEquals(press(project, Key.End).taskName, "test")
    assertEquals(press(project, Key.PageDown, Key.PageUp).taskName, "compile")
  }

  test("space selects a module, 'a' selects or deselects all listed ones") {
    val modules = project.copy(pane = Pane.Modules)
    val one = press(modules, Key.Down, Key.Char(' '))
    assertEquals(one.selectedModuleIds, Set("core-test"))
    assertEquals(press(one, Key.Char(' ')).selectedModuleIds, Set.empty)
    val all = press(one, Key.Char('a'))
    assertEquals(all.selectedModuleIds, Set("core", "core-test", "web"))
    assertEquals(press(all, Key.Char('a')).selectedModuleIds, Set.empty)
    assertEquals(press(modules, typed("/core") ++ Seq(Key.Enter, Key.Char('a'))*).selectedModuleIds, Set("core", "core-test"))
  }

  // ---- runs ----

  test("the highlighted run stays the same when a new one is added") {
    val state = press(project.copy(pane = Pane.Runs, runs = Seq(exec("b"), exec("a"))), Key.Down)
    val (updated, _) = newApp().update(RunsResp(Right(Seq(exec("c"), exec("b"), exec("a")))), state)
    assertEquals(updated.highlightedRun.map(_.execId), Some("a"))
  }

  test("the newest run stays highlighted if it was before") {
    val state = project.copy(pane = Pane.Runs, runs = Seq(exec("a")))
    val (updated, _) = newApp().update(RunsResp(Right(Seq(exec("b"), exec("a")))), state)
    assertEquals(updated.highlightedRun.map(_.execId), Some("b"))
  }

  test("'c' only cancels an active run") {
    val state = project.copy(pane = Pane.Runs, runs = Seq(exec("a")))
    assertEquals(newApp().update(KeyPressed(Key.Char('c')), state)._2, Cmd.none[Msg])
    val active = state.copy(runs = Seq(exec("a", "RUNNING")))
    assertNotEquals(newApp().update(KeyPressed(Key.Char('c')), active)._2, Cmd.none[Msg])
  }

  test("the output follows its end, unless scrolled up") {
    def output(lines: Int) = (1 to lines).map(i => s"line-$i.").mkString("\n")
    val opened = press(project.copy(pane = Pane.Runs, runs = Seq(exec("a", "RUNNING", output(100)))), Key.Enter)
    assert(DashboardView.render(opened).contains("line-100."))

    def longer(state: DashboardState) = newApp().update(RunsResp(Right(Seq(exec("a", "RUNNING", output(200))))), state)._1
    assert(DashboardView.render(longer(opened)).contains("line-200."))

    val scrolled = press(opened, Key.Home)
    assert(DashboardView.render(longer(scrolled)).contains("line-1."))
    assert(DashboardView.render(press(longer(scrolled), Key.End)).contains("line-200."))
    assertEquals(press(scrolled, Key.Escape).openRun, None)
  }

  test("a run with processes to run hands the terminal off, the oldest one first") {
    val app = newApp()
    app.update(RunsResp(Right(Seq(exec("a", "RUNNING")))), project)
    assertEquals(app.handOff, None)

    val state = project.copy(selectedModuleIds = Set("core"))
    val runs = Seq(exec("c", DederApi.ProcessReady), exec("b", DederApi.ProcessReady), exec("a"))
    val (_, cmd) = app.update(RunsResp(Right(runs)), state)
    assertEquals(cmd, Cmd.exit[Msg])
    assertEquals(app.handOff.map(_.run.execId), Some("b"))

    // continues where it was
    val resumed = newApp(initialState = app.handOff.map(_.state))
    assertEquals(resumed.init._1, state.copy(runs = runs))
  }

  // ---- the other tabs ----

  test("number keys switch tabs, from the top") {
    val state = press(project.copy(scroll = 3), Key.Char('3'))
    assertEquals((state.activeTab, state.scroll), (Tab.History, 0))
  }

  test("'s' changes the sort order of the history") {
    val orders = Seq.iterate(project.copy(activeTab = Tab.History), 5)(press(_, Key.Char('s'))).map(_.historySort)
    assertEquals(orders, SortOrder.values.toSeq ++ Seq(SortOrder.Newest))
  }

  test("scrolling stops at both ends") {
    val history = (1 to 50).map(i => ApiHistoryEntry(s"r$i", "CLI", s"task-$i.", Seq.empty, i, 1, success = true))
    val state = project.copy(activeTab = Tab.History, history = history)
    assertEquals(press(state, Key.Up).scroll, 0)
    val end = press(state, Key.End)
    assert(DashboardView.render(end).contains("task-1."))
    assertEquals(press(end, Key.Down).scroll, end.scroll)
  }

  // ---- drawing ----

  test("every tab fits the terminal exactly") {
    val long = "x" * 300
    val full = project.copy(
      modules = (1 to 50).map(i => ApiModule(s"$long$i", "scala", 0)),
      currentRequests = Seq(
        ApiRequestStatus("r", "CLI", long, Seq(long), 0, ApiRequestState.AcquiringLocks, Some(ApiLockProgress(0, 1, Some(long), None)), None)
      ),
      history = (1 to 50).map(i => ApiHistoryEntry(s"r$i", "CLI", long, Seq(long), i, 1, success = false)),
      taskStats = Seq(ApiTaskAggregate(long, 1, 1, 1, 1, 1, 1, long)),
      errors = Seq(ApiErrorSummaryEntry(long, Seq(long), 1)),
      runs = (1 to 50).map(i => exec(s"e$i", output = long)),
      actionError = Some(long)
    )
    for {
      size <- Seq(ScreenSize(60, 18), ScreenSize(80, 24), ScreenSize(200, 60))
      state <- Tab.values.toSeq.map(tab => full.copy(activeTab = tab)) ++ Seq(full.copy(openRun = Some(OpenRun("e1"))))
    } {
      val lines = DashboardView.render(state.copy(size = size)).replaceAll("\u001b\\[[0-9;]*m", "").split("\n", -1).toSeq
      assertEquals(lines.size, size.height - 1, state.activeTab)
      assert(lines.forall(_.length < size.width), s"${state.activeTab} $size ${lines.map(_.length).max}")
    }
  }
}
