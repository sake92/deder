---
layout: howto.html
title: Use Deder with AI coding agents
---

# Use Deder with AI coding agents

AI coding agents (Claude Code, Codex, Cursor etc.) run `deder` like any other CLI.
Deder's default output is made for humans: colors, progress lines, info logs.
A few flags make it shorter and easier to parse, which saves the agent's context and tokens.

## Quiet, plain output

```shell
deder exec --log-level warning --no-color -t compile -m mymodule
```

- `--log-level warning` (or `-l warning`) hides info logs and progress, warnings and errors are still shown.
  Valid levels are `error`, `warning`, `info`, `debug`, `trace`.
- `--no-color` disables ANSI colors. Every command accepts it.
- Set `NO_COLOR=1` in the environment instead, when passing flags is inconvenient.

Long output is shortened:

- Compilation shows the first 50 errors and the first 50 warnings of each module, and how many more there are.
  Fix those first and compile again, or use `--log-level debug` to see all of them.
- Tests show the message and stack trace of the first 20 failures of each framework in a test JVM, and only the names of the others.
- The test summary lists the first 20 failed tests of each module. To run all of them again, use `deder exec -t test --failed`.

When Deder's output doesn't go to a terminal it is already plain (no progress bars or redraws).

## Scope the work

Building or testing the whole project is slow and noisy. Select only what is needed:

```shell
deder exec -t compile -m mymodule              # one module
deder exec -t compile -m app% -m ~app-test     # % wildcard, ~ excludes
deder exec -t test -m mymodule-test            # tests of one module
deder exec -t test com.example.MySuite         # one suite
deder exec -t test com.example.MySuite#myTest  # one test
deder exec -t test com.example.%               # suites matching a prefix
deder exec -t test --failed                    # only the tests that failed before
```

## Explore the build with structured output

`modules`, `tasks`, `plan` and `exec` accept `--format` (`-f`): `plain`, `json`, `densejson`, `dot` or `mermaid`.
`densejson` is JSON without whitespace, the most compact for agents:

```shell
deder modules --format densejson                         # all modules
deder modules -m common --depth-up 1 --format densejson  # common and the modules that depend on it directly
deder tasks -m common --format densejson                 # tasks available on a module
deder plan -m app -t assembly --format densejson         # what a task would run
```

With `-m`, `modules` lists only the selected modules.
`--depth-down N` adds their dependencies and `--depth-up N` the modules that depend on them, up to `N` hops.

## Format and lint

Format with the built-in scalafmt app, and fix with scalafix:

```shell
deder exec -t runMvnApp -m mymodule fmt       # format sources
deder exec -t runMvnApp -m mymodule fmtCheck  # check formatting only
deder exec -t fix -m mymodule                 # apply scalafix rules
deder exec -t fixCheck -m mymodule            # check scalafix rules only
```

## See what the server is doing

`deder api` speaks the [Deder Tooling Protocol](/reference/tooling-protocol.html): JSON-RPC, one message per line on
stdin/stdout. It sees every request the server runs, also those started from a terminal or an IDE, with their progress
and output:

```shell
echo '{"jsonrpc":"2.0","id":1,"method":"requests/list"}' | deder api      # what is running now
echo '{"jsonrpc":"2.0","id":2,"method":"requests/history","params":{"limit":5}}' | deder api
echo '{"jsonrpc":"2.0","id":3,"method":"requests/output","params":{"requestId":"<id>"}}' | deder api
```

## Find out why a build is slow

Agents can record what the server does to a file, and read it with `jq`: the slowest tasks, and the chain of dependent tasks
that decides how long the build takes. There is no collector or UI to run. See [Profile a build](/howtos/profile-builds.html).

## Diagnose problems

When the server won't start, the build behaves strangely, or the IDE won't connect, run:

```shell
deder doctor
```

It checks Java, `deder.pkl`, `.deder/server.properties`, the server process, plugins and BSP setup, and prints a hint for every problem.
It exits with `1` if any check fails.
See [Doctor](/reference/doctor.html) for all checks.

If a server is stuck, `deder shutdown` stops it, the next command starts a fresh one.
Agents shouldn't use `deder shutdown --all` on their own: it stops the servers of all projects, including builds of other agents.
Server logs are in `.deder/logs/server.log`.

## Give your agent up-to-date Deder docs with Context7

Agents often know little about Deder, or know an older version.
[Context7](https://context7.com/sake92/deder) serves the current Deder docs and examples to agents,
together with rules for using Deder correctly (e.g. that the client and server versions may differ).

Set Context7 up once for the agents on your machine (requires Node.js):

```shell
npx ctx7 setup
```

It asks whether to install it as a **skill** (the agent uses the `ctx7` CLI, no MCP needed) or as an **MCP server**.
See the [Context7 docs](https://context7.com/docs) for other options and clients.

Then add `use library /sake92/deder` to a prompt, or put it in your agent instructions (see the snippet below),
so the agent looks up the Deder docs instead of guessing:

```shell
ctx7 docs /sake92/deder "how to cross-build for Scala.js"
```

## Tell your agent about it

Agents read instructions from files like `AGENTS.md` or `CLAUDE.md` in your repository.
Paste this snippet into it and adapt the module names:

````markdown
## Building with Deder

This project is built with [Deder](https://sake92.github.io/deder/) (`deder.pkl`).
For Deder docs, use Context7 library `/sake92/deder` (https://context7.com/sake92/deder).

- Run commands quietly: `deder exec --log-level warning --no-color ...`, or set `NO_COLOR=1`.
- Scope work with `-m <module>` and `-t <task>`, don't build the whole project.
  `%` is a wildcard and `~` excludes, e.g. `-m app% -m ~app-test`.
- Run tests selectively: `deder exec -t test -m <module>`, `deder exec -t test <suite>`, `deder exec -t test <suite>#<test>`.
- When fixing failing tests, repeat `deder exec -t test --failed -m <module>` until they pass: it runs only the tests that failed before. Then run all tests of the affected modules, because `--failed` doesn't notice newly broken tests.
- Explore the build with `deder modules`, `deder tasks -m <module>` and `deder plan -m <module> -t <task>`, add `--format densejson` for compact JSON.
- If the server won't start or the build behaves strangely, run `deder doctor` and follow its hints.
  `deder shutdown` stops a stuck server, logs are in `.deder/logs/server.log`.
  Never run `deder shutdown --all` unless asked to: it also stops the servers of other projects.
- To find out why a build is slow, record a trace and look at its longest chain of tasks: https://sake92.github.io/deder/howtos/profile-builds.html
- Format with `deder exec -t runMvnApp -m <module> fmt`, lint with `deder exec -t fix -m <module>`.
- Clean a module's cached outputs with `deder clean -m <module>` (add `-t <task>` for one task).
````
