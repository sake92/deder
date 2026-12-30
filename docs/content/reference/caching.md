---
layout: reference.html
title: Task caching
---

# Task caching

Deder caches task outputs on disk so tasks whose inputs haven't changed don't re-run. This is separate from Scala incremental compilation: when `compile` does run it invokes Zinc, which does incremental compilation internally.

## Cached vs always-run tasks

Whether a task is *cached* or *always runs* is noted in the [Task Reference](/reference/tasks.html) — that page is the authoritative inventory.

`compile` is cached: when its inputs are unchanged, Zinc is not invoked at all. When it does run, Zinc recompiles only the affected sources.

## Where cached data lives

Every cached task writes a `metadata.json` (plus any task-specific artifacts) under:

```
.deder/out/<module-id>/<task-name>/metadata.json
```

`metadata.json` stores the task's stored value, `inputsHash`, and `outputHash`.

## Complete cache restores

Cache reuse assumes all cached artifacts were copied or restored completely. Deder does not check artifact presence or contents on cache hits. Missing or manually deleted outputs require cleaning and rebuilding the affected tasks.

## Copying `.deder/out`

Cached results don't contain absolute project paths, so `.deder/out` can be reused in another directory:

- **Supported**: copying or moving a project to another directory on the same machine, and restoring `.deder/out` between CI runners with the same OS and setup.
- **Not supported**: copying between operating systems or CPU architectures (e.g. Linux to macOS or Windows). Start clean there.

In CI, put the OS in the cache key, e.g. {% raw %}`deder-out-${{ runner.os }}-...`{% endraw %} in GitHub Actions. Stop the server with `deder shutdown` before copying, and don't copy the rest of `.deder/`: it holds sockets, locks and logs.

## What invalidates a cached task

- Source **file content** change.
- Source **filename** change within a source directory
- Config value change in `deder.pkl` that the task reads.
- Any dependency task's `outputHash` changing (propagates up the chain).
- A resolved dependency JAR changing while its coordinates stay the same: a SNAPSHOT that coursier re-downloads, or a version republished to the local `~/.m2`.
- A new Deder version that changes how the task works. Other upgrades keep the cache.

## Clearing the cache

`deder clean -m <module-id>` removes `.deder/out/<module>/` entirely (all cached artifacts and metadata for that module). Multiple `-m` flags clean multiple modules:

```shell
deder clean -m mymodule
deder clean -m mod1 -m mod2
```

`deder clean -t <task-name>` removes `.deder/out/<module>/<task>/` for the specified task across all modules. Combine `-m` and `-t` to target a specific task on specific modules:

```shell
deder clean -t compile
deder clean -m mymodule -t test
deder clean -m mod% -t compile%
```

Wildcard patterns (`%`) are supported for both `-m` and `-t` flags.
