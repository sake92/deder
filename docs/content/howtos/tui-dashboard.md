---
title: TUI Dashboard
layout: howto.html
---

# TUI Dashboard

A terminal-based dashboard that runs tasks and shows live requests, recent history and stats.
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

## Running Tasks

The Tasks tab has three lists: tasks, modules and the runs you started. `Tab` moves between them.

```text
╭─ Tasks /test ────────────────────╮╭─ Modules (1 selected) ─────────────────╮
│› test                            ││  [ ] deder-common-test     scala-test  │
│  testClasses                     ││› [x] server-test           scala-test  │
│  testInMemory                    ││  [ ] tooling-client-test   scala-test  │
╰──────────────────────────────────╯╰────────────────────────────────────────╯
╭─ Runs ─────────────────────────────────────────────────────────────────────╮
│› ⠇ test                      1.5s  running    server-test                  │
│  ✓ compile                   8.5s  success    all modules                  │
╰────────────────────────────────────────────────────────────────────────────╯
test on server-test  Run tests in isolated forked JVMs
enter run   space select   a all   / filter   tab next list   1-5 tabs   q quit
```

1. Highlight a task, with the arrows or by filtering: `/`, type a part of its name, `Enter`.
1. Optionally select modules with `Space`. With none selected, the task runs on all modules.
1. Press `Enter` to run it. The line below the lists says what will run.

Only the modules that have the highlighted task are listed.
Tasks that run on one module at a time (`run`, `repl`...) have no checkboxes, they run on the highlighted module.

In the Runs list, `Enter` shows the output of a run and `c` cancels it.
The output follows its end while the task runs, scroll up to stop that and press `End` to follow it again.

## Running Apps

Tasks that run a process in your terminal (`run`, `runNative`, `runJs`, `repl`, `fix`...) work from the Tasks tab too.
When the process is ready, the dashboard makes room for it: it gets the whole terminal, including keyboard input.
`Ctrl+C` stops the process, not the dashboard. When it ends, press `Enter` to return to the dashboard,
where the run's status is based on the exit code of the process.

- The dashboard is hidden while the process runs. For a long-running server, use `deder exec -t run -m app` in another terminal.
- The output of the process is not kept in the dashboard.
- Arguments can't be passed to the task, use `deder exec` for that.
- With a client older than the server, `Ctrl+C` can quit the dashboard as well.

## What It Shows

- **Tasks**: run tasks and see their output
- **Live**: requests that are running or waiting, from the CLI, IDEs and dashboards
- **History**: recent requests with their status and duration, press `s` to change the order
- **Stats**: durations and failures per task, from the recent history
- **Server**: version, project, uptime, memory, JDK and plugins

The last line of the screen always shows the available keys.
