---
layout: reference.html
title: Deder Architecture
---

# Deder Architecture


## General design
- [PKL](https://pkl-lang.org/) for defining a build
- client-server architecture:
    - CLI client that talks newline-delimited JSON via Unix socket
    - BSP client via BSP protocol
    - tools (dashboards, scripts, agents) via the [Tooling Protocol](/reference/tooling-protocol.html)

![Clients connect to the Deder server over the CLI, BSP and Tooling Protocol sockets](/images/deder_architecture.svg)

## BSP server diagnostics

The BSP server publishes compile diagnostics to the IDE as a complete, per-module picture:

- After every compile (live or cache hit), every **current** source file of the module is
  published with `reset=true` — clean files get an empty list, so stale IDE markers are cleared.
- Files that **left** the module (renamed/deleted) receive an explicit empty `reset=true`
  publish, so the client drops their old diagnostics. Without this, an IDE keeps showing
  errors under the old file name after a rename.
- `sourceFiles`/`resources` result hashes bind file **paths** to content hashes, so a rename
  with unchanged content still invalidates the `compile` cache and triggers a recompile with
  the new source set.
- Zinc diagnostics are filtered to the module's current source set, so problems left over in
  Zinc's analysis for removed files are never re-published.

Problems with the build itself are published as diagnostics in `deder.pkl` (or a local `.pkl` file it imports), so
they show up in the IDE's Problems panel instead of only in a popup:

- A dependency that doesn't resolve is reported on the line that declares it, with the modules it affects. A
  transitive one, which has no line of its own, goes on the first line. It is cleared once the dependency resolves,
  whether the next build runs from the IDE or from the CLI.
- An error while evaluating `deder.pkl` (a failed constraint, a `throw`, duplicate module ids, ...) is reported at
  the line Pkl points to in your files, and cleared once the config loads again. Syntax errors are left to the
  [Pkl language server](https://pkl-lang.org/main/current/tools.html), which reports them as you type.
- The same problem from several modules (e.g. a dependency in a template) is listed once. All of a file's build
  problems are published under one build target.

## Code health

The [code health page](/code-health/index.html) shows how the dependencies between the server's files and packages change over time: cycles, hubs and the size of the public API. It is made with [Codeps](https://github.com/sake92/codeps).
