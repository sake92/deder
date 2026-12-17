---
title: TUI Dashboard
layout: howto.html
---

# TUI Dashboard

A terminal-based dashboard that displays modules, live requests, recent history and stats, and runs tasks.
It reads the server over the [Deder Tooling Protocol](https://sake92.github.io/deder/reference/tooling-protocol.html).

## Running

It ships in the Deder server as the built-in `tui` tool, so there is nothing to install. Run it from your project root:

```bash
deder tool tui
deder tool tui -- --poll-ms 2000
```

| Flag | Default | Description |
|------|---------|-------------|
| `--socket` | `.deder/server-tooling.sock` | Tooling Protocol socket of the Deder server |
| `--poll-ms` | `1000` | Interval (ms) between data fetches |

Press `q` or `Ctrl+C` to quit. The dashboard also quits when the Deder server stops (`deder shutdown`, inactivity).

## What It Shows

- **Header** — server socket and quit instructions
- **Stats** — total requests served, errors, and server uptime
- **Modules table** — module ID, type, and dependency count
- **Current Requests** — tasks currently executing, with module IDs
- **Recent History** — recently completed tasks with success/failure status and duration

## Screenshots

<article>
  <img src="/images/tui-dashboard/modules.png" alt="Modules tab">
  <footer>Modules tab — module ID, type, and dependency count</footer>
</article>

<article>
  <img src="/images/tui-dashboard/tasks_run.png" alt="Tasks run tab">
  <footer>Tasks tab — trigger builds and view execution logs with log level filtering</footer>
</article>
