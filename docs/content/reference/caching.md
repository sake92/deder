---
layout: reference.html
title: Task caching
---

# Task caching

Deder caches task outputs on disk so tasks whose inputs haven't changed don't re-run. This is separate from Scala incremental compilation: when `compile` does run it invokes Zinc, which does incremental compilation internally.

## How caching behaves

### Cached vs always-run tasks

Whether a task is *cached* or *always runs* is noted in the [Task Reference](/reference/tasks.html) — that page is the authoritative inventory.

To verify against source, grep `server/src` for `CachedTaskBuilder` (cached). Always-run tasks extend `TaskImpl` — this includes `TaskBuilder`-constructed tasks as well as `ConfigValueTask` (config reads) and `SourceFileTask`/`SourceFilesTask` (source-file tracking).

`compile` is cached: when its inputs are unchanged, Zinc is not invoked at all. When it does run, Zinc recompiles only the affected sources.

### Where cached data lives

Every cached task writes a `metadata.json` (plus any task-specific artifacts) under:

```
.deder/out/<module-id>/<task-name>/metadata.json
```

`metadata.json` stores the task's stored value, `inputsHash`, and `outputHash`.

Before a task re-executes, its previous metadata is removed. New metadata is written to a temporary file in the same directory, then published with an atomic move. A failed execution or metadata write leaves no reusable entry from that execution. Temporary files are removed on handled failures; an abrupt process termination can leave an unused temporary file. Artifact writes themselves are not transactional.

### Task implementation versions

`CachedTaskBuilder.withCacheVersion(n)` sets a task-specific implementation version. The default, `0`, preserves the original cache-key calculation and existing entries. Nonzero versions are included in the input hash; changing the version invalidates that task's stored result. Deder's release/build version is not part of this key.

Downstream invalidation continues to follow dependency output hashes. A task whose output identity includes its input hash, such as `compile`, propagates the version change through that identity; an unchanged value-based result can remain reusable downstream.

### Complete cache restores

Cache reuse assumes all cached artifacts were copied or restored completely. Deder does not check artifact presence or contents on cache hits. Missing or manually deleted outputs require cleaning and rebuilding the affected tasks. No output manifests are maintained.

### Copying `.deder/out`

Cached results don't contain absolute project paths, so `.deder/out` can be reused in another directory:

- **Supported**: copying or moving a project to another directory on the same machine, and restoring `.deder/out` between CI runners with the same OS and setup.
- **Not supported**: copying between operating systems or CPU architectures (e.g. Linux to macOS or Windows). Start clean there.

In CI, put the OS in the cache key, e.g. {% raw %}`deder-out-${{ runner.os }}-...`{% endraw %} in GitHub Actions. Stop the server with `deder shutdown` before copying, and don't copy the rest of `.deder/`: it holds sockets, locks and logs.

### What invalidates a cached task

- Source **file content** change.
- Source **filename** change within a source directory
- Config value change in `deder.pkl` that the task reads.
- Any dependency task's `outputHash` changing (propagates up the chain).
- A resolved dependency JAR changing while its coordinates stay the same: a SNAPSHOT that coursier re-downloads, or a version republished to the local `~/.m2`.
- An explicit task implementation version change.

### Clearing the cache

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

## How caching works

### Two task kinds

- **`TaskImpl`** — always executes. Computes `outputHash = Hashable[T].hashStr(result)` so downstream tasks can detect changes. No `inputsHash` is stored; `changed` is always reported as `true`.
- **`CachedTask`** — computes `inputsHash` from dependency output hashes, arguments (only for tasks that use them, so `test MySuite` doesn't recompile), and an optional task implementation version. If a `metadata.json` with the same `inputsHash` already exists on disk, the stored result is reused; otherwise the task re-executes and writes new metadata. `changed = newOutputHash != oldOutputHash`. A `CachedTask` must have at least one dep — enforced at compile time via `Deps <:< NonEmptyTuple` on `CachedTaskBuilder.build`.

### The hash chain

```
sources (SourceFilesTask) ──────────► always runs
         │                             outputHash = hash(file paths and contents)
         ▼
sourceFiles (CachedTask) ───────────► inputsHash = hash(dep outputHashes)
         │                             outputHash = hash(file paths and contents)
         ▼
compile (CachedTask) ───────────────► skips if its inputs are unchanged
         │                             outputHash = hash(its inputsHash, error/warning/source counts)
         ▼
assembly (CachedTask) ──────────────► skips if its dependencies' outputHashes are unchanged
```

`compile` is identified by its inputs, not by hashing its class files: compiler output isn't byte-stable, and hashing it is slow.

### `Hashable[T]` derivation

`Hashable` is the plugin API's type class (`plugin-api/src/ba/sake/deder/plugin/Hashable.scala`), shared by core and plugin tasks; the server's own types (`DederPath`, `CompileResult`, ...) define instances in their companions. Standard instances: `Int`, `Long`, `String`, `Boolean`, `os.Path`, `Option[T]`, `Seq[T]`, `Map[K,V]`, tuples. Their encodings are part of every cache key and pinned by `PluginHashableSuite`. A low-priority given derives `Hashable[T]` from `JsonRW[T]` by hashing the JSON string, so any config type is automatically hashable. Explicit instances take priority — `os.Path` hashes file/directory contents (recursively, with leaf names bound to child hashes) rather than the path string.

### Anti-pattern: never content-hash a task's own outputs

`Hashable[os.Path]` / `Hashable[DederPath]` hash directory **contents** recursively, and a cache key is built from its dependencies' `outputHash`es. Therefore a task must **never** take a content-hashed dependency (`dependsOn`) on a directory that the task itself — or any task downstream of it — writes into.

This is **not** a task-graph cycle, so cycle detection will not catch it. The DAG stays acyclic; the coupling is through the **filesystem**: e.g. `compile` would write the class dir that one of its own dependencies content-hashes. The consequences:

- **The task can never cache-hit.** Each run rewrites its output → its own next input hash changes → it re-runs forever. Compounded by the fact that `.class` / `.semanticdb` bytes are *not* byte-stable across otherwise-identical recompiles.
- **Every build pays a full content re-hash** of a large output tree — e.g. ~14k `.class` files for a ~1.3k-source module is several seconds, even on a no-op.

Rules:

1. A task's cache key must be derived only from its true **inputs** (sources, compiler options, *upstream* module outputs) — never its own outputs.
2. If a task needs an output path at **execute time** (e.g. the module's own classes dir on the compiler classpath, needed for javac annotation processing where generated Java sources feed Scala), **derive the path** in `execute` (`ctx.out / os.up / "classes"`) — do not add a content-hashed `dependsOn`.
3. Represent a produced directory's "version" by its **producer's input hash** (identity), not by re-hashing its bytes. Cheaper, and immune to non-deterministic compiler output.
4. Build outputs live under `.deder/out/<module>/<task>/`. A content-hashed cache input pointing inside that tree (for the same or a downstream module) is the smell to watch for — consider it a bug.

`compile` follows these rules: it depends on `dependencyJars` rather than `compileClasspath` (which contains its own classes directory), and derives its classes, SemanticDB and generated sources directories at execute time.

### Dependency JARs

Dependency coordinates don't identify a JAR: a SNAPSHOT that coursier re-downloads, or a version republished to the local `~/.m2`, changes the JAR but not its coordinates. So a cached task that uses dependency JARs must depend on a task that resolves them, never on the coordinates alone, and that task must be uncached: a cache hit reuses the stored `outputHash`, the hash of the JARs it first resolved.

The uncached tasks `dependencyJars`, `compileOnlyJars`, `compilerJars`, `scalacPlugins`, `javacAnnotationProcessors` and `replJars` return `DependencyJars` (`server/src/ba/sake/deder/deps/DependencyJars.scala`). Resolution is memoized in `DependencyResolver`, and the `Hashable` reads only the JARs that can change:

- a release JAR in the coursier cache is hashed by its path inside the cache: it never changes, and the hash is the same on every machine
- a SNAPSHOT JAR, or a JAR outside the coursier cache (e.g. `~/.m2`), is hashed by its contents

Zinc notices changed classpath JARs, but of compiler plugins and annotation processors it only compares the paths in the options. So `compile` keeps their hash in `zinc/compiler-plugins.hash` and recompiles all sources when it changes.

### Known limitations

- **Transitive dep hashing is first-level only.** A change deep in the dep chain doesn't necessarily invalidate downstream cache. Only if the direct task deps results have changed, the cached task will be reevaluated
- **`Hashable[os.Path]` throws on non-file non-directory existing paths** (e.g. sockets). Missing paths return `""`.
