---
title: Web Dashboard
layout: howto.html
---

# Web Dashboard

A web app that shows modules info, the modules graph, live requests, history and stats, and runs tasks.
It is a Deder tool, not a plugin: it reads the server over the
[Deder Tooling Protocol](https://sake92.github.io/deder/reference/tooling-protocol.html), so it sees every request,
whether it came from the CLI, an IDE (BSP) or the dashboard itself.

## Running

It ships in the Deder server as the built-in `webui` tool, so there is nothing to install. Run it from your project root:

```bash
deder tool webui
deder tool webui -- --port 8080
```

By default it is available at http://127.0.0.1:9292.
It stops when the Deder server stops (`deder shutdown`, inactivity).

| Flag | Default | Description |
|------|---------|-------------|
| `--host` | `127.0.0.1` | Address to listen on |
| `--port` | `9292` | Port to listen on |
| `--refresh-ms` | `1000` | Auto-refresh interval of the pages |
| `--tasks-max-concurrent` | `3` | Tasks run from the dashboard at the same time (without the apps they started) |
| `--tasks-max-history` | `200` | Task runs kept in the Tasks page |
| `--socket` | `.deder/server-tooling.sock` | Tooling Protocol socket of the Deder server |

## Running apps

Tasks that run a process (like `run`) start it as a child of the dashboard, in the project root.
Its output is shown in the Tasks page, and the **Stop** button stops it.

- running the same app again stops the previous one first
- all apps are stopped when the dashboard exits
- running apps don't count towards `--tasks-max-concurrent`
- if a task runs several processes (e.g. `fix` on several modules), they run one after another, up to the first one that fails
- only the end of a long output is kept
- the app can't read any input, so `repl` only shows a warning: run it from a terminal

## Screenshots

<article>
  <img src="/images/web-dashboard/home.png" alt="Server info">
  <footer>Server info — Deder version, uptime, JVM stats, and plugins</footer>
</article>

<article>
  <img src="/images/web-dashboard/modules_list.png" alt="Modules list">
  <footer>Modules list — filterable table with type badges</footer>
</article>

<article>
  <img src="/images/web-dashboard/modules_graph.png" alt="Modules graph">
  <footer>Module dependency graph with type coloring</footer>
</article>

<article>
  <img src="/images/web-dashboard/tasks_run.png" alt="Tasks run">
  <footer>Tasks — trigger builds and view execution logs</footer>
</article>

<article>
  <img src="/images/web-dashboard/stats_live.png" alt="Live stats">
  <footer>Live stats — queued, executing, and acquiring requests</footer>
</article>

<article>
  <img src="/images/web-dashboard/stats_history.png" alt="Stats history">
  <footer>History — filterable, sortable build run history</footer>
</article>

<article>
  <img src="/images/web-dashboard/stats_aggregate.png" alt="Stats aggregate">
  <footer>Aggregates — per-task stats, heaviest modules, error summary</footer>
</article>
