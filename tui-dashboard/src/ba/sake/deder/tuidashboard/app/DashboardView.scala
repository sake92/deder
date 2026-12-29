package ba.sake.deder.tuidashboard.app

import java.time.{Instant, ZoneId}
import java.time.format.DateTimeFormatter
import ba.sake.deder.tuidashboard.model.*
import layoutz.*
import Widgets.*

/** Draws the dashboard, exactly as big as the terminal.
  *
  * Only uses characters that are one column wide everywhere: terminals and layoutz disagree on the width of emojis and
  * of symbols like ▶, which breaks the borders.
  */
object DashboardView {

  private val Muted = Color.BrightBlack
  private val TimeFormat = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

  /** Lines around the content: title, tabs, a blank one, and at the bottom the status and the keys. */
  private val FrameHeight = 5

  def render(state: DashboardState): String = {
    val width = contentWidth(state)
    val content = state.activeTab match {
      case Tab.Tasks => state.openedRun.map(runOutput(state, _)).getOrElse(tasksTab(state))
      case _ =>
        val (header, body) = scrolledTab(state)
        val visible = body.slice(state.scroll, state.scroll + bodyHeight(state, header))
        (header ++ visible).map(_.fit(width).render).mkString("\n")
    }
    val lines = content.linesIterator.toSeq
    val height = contentHeight(state)
    val frame = Seq(titleLine(state).fit(width).render, tabsLine(state).fit(width).render, "") ++
      lines.take(height).padTo(height, "") ++
      Seq(statusLine(state).fit(width).render, keysLine(state).fit(width).render)
    frame.mkString("\n")
  }

  // one column and row are left free: writing to the last ones can wrap or scroll the screen
  private def contentWidth(state: DashboardState): Int = (state.size.width - 1) max 40
  private def contentHeight(state: DashboardState): Int = (state.size.height - 1 - FrameHeight) max 10

  // ---- around the content ----

  private def titleLine(state: DashboardState): Line = {
    val info = state.serverInfo
    Line(
      Span("Deder", Color.Cyan, bold = true),
      Span(info.map(i => s" ${i.dederVersion}").getOrElse(""), Muted),
      Span(info.map(i => s"  ${i.projectRoot}").getOrElse("  connecting..."))
    )
  }

  private def tabsLine(state: DashboardState): Line =
    Line(Tab.values.toSeq.flatMap { tab =>
      val live = if tab == Tab.Live && state.currentRequests.nonEmpty then s" (${state.currentRequests.size})" else ""
      val active = tab == state.activeTab
      Seq(
        Span(s"${tab.ordinal + 1} ", if active then Color.Cyan else Muted),
        Span(tab.title + live, if active then Color.Cyan else Color.NoColor, bold = active),
        Span("   ")
      )
    }*)

  private def statusLine(state: DashboardState): Line = {
    val error = state.actionError.orElse(state.fetchErrors.toSeq.sorted.headOption.map((what, err) => s"$what: $err"))
    error match {
      case Some(err) => Line.of(err.linesIterator.nextOption().getOrElse("Unknown error"), Color.Red)
      case None if state.activeTab == Tab.Tasks && state.openedRun.isEmpty => targetLine(state)
      case None                                                            => Line.Empty
    }
  }

  /** Says what Enter would run. */
  private def targetLine(state: DashboardState): Line = state.runTarget match {
    case Left(reason) => Line.of(reason, Color.Yellow)
    case Right((task, moduleIds)) =>
      val where = moduleIds match {
        case Seq()  => "all modules"
        case Seq(m) => m
        case _      => s"${moduleIds.size} modules"
      }
      val description = state.task.map(_.description).filter(_.nonEmpty).map(d => s"  $d").getOrElse("")
      Line(Span(task, Color.Cyan, bold = true), Span(" on "), Span(where, Color.Cyan), Span(description, Muted))
  }

  private def keysLine(state: DashboardState): Line = {
    val keys =
      if state.activeTab != Tab.Tasks then
        Seq("↑↓" -> "scroll") ++ (if state.activeTab == Tab.History then Seq("s" -> "sort") else Seq.empty)
      else if state.openedRun.isDefined then
        Seq("↑↓" -> "scroll", "end" -> "follow") ++ cancelKey(state.openedRun) ++ Seq("esc" -> "back")
      else if state.filtering then Seq("type" -> "to filter", "↑↓" -> "move", "enter" -> "done", "esc" -> "clear")
      else {
        val clear = if state.filter.nonEmpty then Seq("esc" -> "clear filter") else Seq.empty
        val panes = Seq("tab" -> "next list")
        state.pane match {
          case Pane.Tasks => Seq("enter" -> "run", "/" -> "filter") ++ clear ++ panes
          case Pane.Modules =>
            val select = if state.task.exists(_.singleton) then Seq.empty else Seq("space" -> "select", "a" -> "all")
            Seq("enter" -> "run") ++ select ++ Seq("/" -> "filter") ++ clear ++ panes
          case Pane.Runs => Seq("enter" -> "output") ++ cancelKey(state.highlightedRun) ++ panes
        }
      }
    val quit = if state.filtering then Seq.empty else Seq("1-5" -> "tabs", "q" -> "quit")
    Line((keys ++ quit).flatMap((key, action) => Seq(Span(key, Color.Cyan), Span(s" $action   ", Muted)))*)
  }

  private def cancelKey(run: Option[ApiExecEntry]): Seq[(String, String)] =
    if run.exists(_.isActive) then Seq("c" -> "cancel") else Seq.empty

  // ---- Tasks ----

  private def tasksTab(state: DashboardState): String = {
    val width = contentWidth(state)
    val runsHeight = (contentHeight(state) / 3) max 4
    val listsHeight = contentHeight(state) - runsHeight
    val tasksWidth = (width / 2) min 36
    def title(name: String, pane: Pane, filter: String) =
      if state.filtering && state.pane == pane then s"$name /$filter▏"
      else if filter.nonEmpty then s"$name /$filter"
      else name

    val tasksPanel = listPanel(
      title("Tasks", Pane.Tasks, state.taskFilter),
      ScreenSize(tasksWidth, listsHeight),
      state.pane == Pane.Tasks,
      state.visibleTasks,
      state.taskIndex,
      "no tasks"
    )(t => Line.of(t.name))

    val singleton = state.task.exists(_.singleton)
    val selectedCount = state.supportedModules.count(m => state.selectedModuleIds(m.id))
    val modulesNote = if singleton || state.selectedModuleIds.isEmpty then "" else s" ($selectedCount selected)"
    val modulesWidth = width - tasksWidth
    val typeWidth = state.visibleModules.map(_.`type`.length).maxOption.getOrElse(0)
    // borders, the marker, the checkbox and a gap
    val idWidth = (modulesWidth - typeWidth - 10) min state.visibleModules.map(_.id.length).maxOption.getOrElse(0)
    val modulesPanel = listPanel(
      title(s"Modules$modulesNote", Pane.Modules, state.moduleFilter),
      ScreenSize(modulesWidth, listsHeight),
      state.pane == Pane.Modules,
      state.visibleModules,
      state.moduleIndex,
      "no modules"
    ) { m =>
      val checkbox =
        if singleton then Span("")
        else if state.selectedModuleIds(m.id) then Span("[x] ", Color.Cyan)
        else Span("[ ] ", Muted)
      Line(checkbox, Span(column(m.id, idWidth)), Span(s"  ${m.`type`}", Muted))
    }

    val runsPanel = listPanel(
      "Runs",
      ScreenSize(width, runsHeight),
      state.pane == Pane.Runs,
      state.runs,
      state.runIndex,
      "nothing was run yet"
    ) { run =>
      val (mark, color) = runMark(run.status)
      Line(
        Span(s"$mark ", color),
        Span(column(run.taskName, 20)),
        Span("  "),
        Span(columnRight(runDuration(run), 8), Muted),
        Span("  "),
        Span(column(run.status.toLowerCase, 9), color),
        Span("  "),
        Span(modulesLabel(run.moduleIds), Muted)
      )
    }

    // the panels have the same height
    val lists = tasksPanel.linesIterator.zip(modulesPanel.linesIterator).map(_ + _).mkString("\n")
    s"$lists\n$runsPanel"
  }

  // ---- output of a run ----

  private def runOutput(state: DashboardState, run: ApiExecEntry): String = {
    val (mark, color) = runMark(run.status)
    val lines = outputLines(state, run)
    val height = outputHeight(state)
    val top = outputTop(state)
    val width = contentWidth(state)
    val position = if lines.size > height then s"  ${(top + height) min lines.size}/${lines.size}" else ""
    val header = Line(
      Span(s"$mark ", color),
      Span(run.taskName, bold = true),
      Span(s"  ${run.status.toLowerCase}", color),
      Span(s"  ${runDuration(run)}$position", Muted),
      Span(s"  ${modulesLabel(run.moduleIds)}", Muted)
    )
    val rows = Seq(header, Line.of("─" * width, Muted)) ++ lines.slice(top, top + height)
    rows.map(_.fit(width).render).mkString("\n")
  }

  private def outputHeight(state: DashboardState): Int = contentHeight(state) - 2

  /** First visible line of the opened output. */
  def outputTop(state: DashboardState): Int = {
    val last = maxOutputTop(state)
    state.openRun.flatMap(_.top).getOrElse(last).min(last)
  }

  def maxOutputTop(state: DashboardState): Int =
    state.openedRun.map(run => (outputLines(state, run).size - outputHeight(state)) max 0).getOrElse(0)

  private def outputLines(state: DashboardState, run: ApiExecEntry): Seq[Line] = {
    val width = contentWidth(state)
    def colored(text: String, color: Color) = wrapText(text, width).map(Line.of(_, color))
    val (debug, shown) = run.output.linesIterator.toSeq.partition(_.startsWith("[DEBUG]"))
    val output = shown.flatMap { line =>
      val color =
        if line.startsWith("[ERROR]") then Color.Red
        else if line.startsWith("[WARN") then Color.Yellow
        else Color.NoColor
      colored(line, color)
    }
    val hidden = if debug.isEmpty then Seq.empty else Seq(Line.of(s"(${debug.size} debug lines hidden)", Muted))
    val summary = run.renderedSummary.filter(_.nonEmpty).toSeq.flatMap(colored(_, Color.NoColor))
    val error = run.error.toSeq.flatMap(colored(_, Color.Red))
    val all = output ++ hidden ++ summary ++ error
    if all.nonEmpty then all
    else Seq(Line.of(if run.isActive then "Waiting for output..." else "No output", Muted))
  }

  // ---- the other tabs: fixed lines on top, and scrolled ones ----

  def maxScroll(state: DashboardState): Int =
    if state.activeTab == Tab.Tasks then 0
    else {
      val (header, body) = scrolledTab(state)
      (body.size - bodyHeight(state, header)) max 0
    }

  /** How far PageUp and PageDown move. */
  def pageSize(state: DashboardState): Int = (contentHeight(state) - 4) max 1

  private def bodyHeight(state: DashboardState, header: Seq[Line]): Int = contentHeight(state) - header.size

  private def scrolledTab(state: DashboardState): (Seq[Line], Seq[Line]) = state.activeTab match {
    case Tab.Tasks   => (Seq.empty, Seq.empty)
    case Tab.Live    => liveTab(state)
    case Tab.History => historyTab(state)
    case Tab.Stats   => statsTab(state)
    case Tab.Server  => (Seq.empty, serverTab(state))
  }

  private def heading(text: String): Line = Line(Span(text, bold = true))

  private def liveTab(state: DashboardState): (Seq[Line], Seq[Line]) = {
    val totals = state.overview match {
      case Some(o) => Line(Span(s"${o.totalRequestsServed} requests served, ${o.totalErrors} failed", Muted))
      case None    => Line.of("Loading...", Muted)
    }
    val activity =
      if state.requestCounts.exists(_ > 0) then
        Line(Span("Activity  ", Muted), Span(sparkline(state.requestCounts.map(_.toDouble)).render, Color.Cyan))
      else Line.Empty
    val columns = heading(s"  ${column("Task", 20)}  ${columnRight("Time", 8)}  ${column("From", 7)}  ${column("State", 26)}  Modules")
    val rows = state.currentRequests.map { r =>
      val (label, color) = r.state match {
        case ApiRequestState.Queued         => ("queued", Color.Yellow)
        case ApiRequestState.AcquiringLocks =>
          val blockedBy = r.lockProgress.flatMap(_.blockingOn).map(b => s"waiting for $b").getOrElse("waiting for locks")
          (blockedBy, Color.Yellow)
        case ApiRequestState.Executing =>
          val progress = r.taskProgress.filter(_.totalStages > 0).map(t => s" ${t.currentStage}/${t.totalStages} tasks")
          (s"executing${progress.getOrElse("")}", Color.Blue)
        case ApiRequestState.Unknown => ("unknown", Muted)
      }
      val mark = if r.state == ApiRequestState.Executing then spinnerFrame else "·"
      Line(
        Span(s"$mark ", color),
        Span(s"${column(r.taskName, 20)}  "),
        Span(s"${columnRight(duration(System.currentTimeMillis() - r.startTimeMs), 8)}  ", Muted),
        Span(s"${column(r.caller, 7)}  ", Muted),
        Span(s"${column(label, 26)}  ", color),
        Span(modulesLabel(r.moduleIds), Muted)
      )
    }
    val body = if rows.isEmpty then Seq(Line.of("  Nothing is running", Muted)) else rows
    (Seq(totals, activity, columns), body)
  }

  private def historyTab(state: DashboardState): (Seq[Line], Seq[Line]) = {
    val sorted = state.historySort match {
      case SortOrder.Newest   => state.history.sortBy(-_.startTimeMs)
      case SortOrder.Oldest   => state.history.sortBy(_.startTimeMs)
      case SortOrder.Longest  => state.history.sortBy(-_.durationMs)
      case SortOrder.Shortest => state.history.sortBy(_.durationMs)
    }
    val columns = heading(s"  ${column("Task", 20)}  ${columnRight("Time", 8)}  ${column("From", 7)}  ${column("Started", 8)}  Modules")
    val rows = sorted.map { h =>
      val (mark, color) = runMark(if h.success then "SUCCESS" else if h.cancelled then "CANCELLED" else "FAILURE")
      Line(
        Span(s"$mark ", color),
        Span(s"${column(h.taskName, 20)}  "),
        Span(s"${columnRight(duration(h.durationMs), 8)}  "),
        Span(s"${column(h.caller, 7)}  ", Muted),
        Span(s"${TimeFormat.format(Instant.ofEpochMilli(h.startTimeMs))}  ", Muted),
        Span(modulesLabel(h.moduleIds), Muted)
      )
    }
    val body = if rows.isEmpty then Seq(Line.of("  No requests yet", Muted)) else rows
    (Seq(Line.of(s"${rows.size} recent requests, ${state.historySort.label} first", Muted), columns), body)
  }

  private def statsTab(state: DashboardState): (Seq[Line], Seq[Line]) = {
    val columns = heading(
      s"${column("Task", 20)}  ${columnRight("Runs", 5)}  ${columnRight("Failed", 6)}  ${columnRight("Average", 8)}  " +
        s"${columnRight("Longest", 8)}  ${columnRight("Total", 8)}  Slowest module"
    )
    val tasks = state.taskStats.map { s =>
      Line(
        Span(s"${column(s.taskName, 20)}  ${columnRight(s.invocations.toString, 5)}  "),
        Span(s"${columnRight(s.errors.toString, 6)}  ", if s.errors > 0 then Color.Red else Muted),
        Span(s"${columnRight(duration(s.avgTimeMs), 8)}  ${columnRight(duration(s.maxTimeMs), 8)}  "),
        Span(s"${columnRight(duration(s.totalTimeMs), 8)}  "),
        Span(s.longestModuleId, Muted)
      )
    }
    val failures =
      if state.errors.isEmpty then Seq.empty
      else
        Seq(Line.Empty, heading("Failed requests")) ++ state.errors.map { e =>
          Line(
            Span(s"${column(e.taskName, 20)}  "),
            Span(s"${columnRight(e.errorCount.toString, 5)}  ", Color.Red),
            Span(modulesLabel(e.moduleIds), Muted)
          )
        }
    val body = if tasks.isEmpty then Seq(Line.of("No requests yet", Muted)) else tasks ++ failures
    (Seq(Line.of("From the recent history", Muted), columns), body)
  }

  private def serverTab(state: DashboardState): Seq[Line] = state.serverInfo match {
    case None => Seq(Line.of("Loading...", Muted))
    case Some(info) =>
      def entry(name: String, value: String) = Line(Span(column(name, 12), Muted), Span(value))
      val plugins =
        if info.plugins.isEmpty then Seq(Line.of("none", Muted))
        else info.plugins.map(p => Line(Span(s"${column(p.id, 20)}  "), Span(p.taskNames.mkString(", "), Muted)))
      Seq(
        entry("Deder", info.dederVersion),
        entry("Project", info.projectRoot),
        entry("Socket", state.serverUrl),
        entry("Uptime", duration(info.uptimeSecs * 1000)),
        entry("Modules", info.moduleCount.toString),
        entry("Memory", s"${info.usedHeapMB} of ${info.maxHeapMB} MB"),
        entry("JDK", s"${info.jdkVersion} (${info.jdkVendor})"),
        entry("OS", s"${info.osName} ${info.osArch}, ${info.processors} processors"),
        Line.Empty,
        heading("Plugins")
      ) ++ plugins
  }

  // ---- shared ----

  private def modulesLabel(moduleIds: Seq[String]): String =
    if moduleIds.isEmpty then "all modules" else moduleIds.mkString(", ")

  private def runDuration(run: ApiExecEntry): String =
    duration(run.endTimeMs.getOrElse(System.currentTimeMillis()) - run.startTimeMs)

  private def spinnerFrame: String = {
    val frames = SpinnerStyle.Dots.frames
    frames((System.currentTimeMillis() / 100 % frames.length).toInt)
  }

  private def runMark(status: String): (String, Color) = status match {
    case "SUCCESS"   => ("✓", Color.Green)
    case "FAILURE"   => ("✗", Color.Red)
    case "CANCELLED" => ("-", Color.Yellow)
    case "RUNNING"   => (spinnerFrame, Color.Blue)
    case _           => ("·", Color.Yellow)
  }
}
