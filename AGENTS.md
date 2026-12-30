# AGENTS.md

## Project Overview

Deder is a **client-server JVM build tool** for Scala/Java projects. 
Configuration is defined in [Pkl](https://pkl-lang.org/) (`deder.pkl`), the server compiles via Zinc, and communication happens over Unix domain sockets. 
It implements the [BSP (Build Server Protocol)](https://build-server-protocol.github.io/) for IDE integration.

Prefer to use these tools/skills if available:
- "scalex" for scala/java definitions, implementations, usages, imports, members, scaladoc, codebase overview, package 
API surface, files, annotated symbols, file contents etc

## Git Worktree (READ THIS FIRST)

**NEVER work directly on `main` unless the user explicitly tells you to.**

Before making any code changes:
1. Create an isolated worktree in a flat folder: `git worktree add .worktrees/<name> -b <name>`
2. The name should describe the change and contain no `/` (e.g., `fix-server-restart-hardening`, `feat-watch-ignore-paths`), so every worktree is one folder directly under `.worktrees/`
3. All edits, commits, and builds happen inside the worktree
4. This keeps `main` clean and avoids conflicts with the running Deder server
5. When finished, always run `deder shutdown && sleep 1` to stop the Deder server — especially before switching branches or deleting the worktree
6. A running Deder server holds `.deder/server-cli.sock` and `.deder/server-bsp.sock`. Leaving it alive can block socket binding on the next worktree, cause stale lockfiles, or leave orphaned compile daemons consuming resources

**Every feature, fix, or refactor starts with a worktree. No exceptions.**

## Architecture

```
client (Java, native-image) --Unix socket--> server (Scala 3)
                                               ├── CLI server  (.deder/server-cli.sock)
                                               └── BSP server  (.deder/server-bsp.sock)
```

- **`client/`** — Pure Java CLI client. Sends JSON messages over Unix socket, receives streamed responses. GraalVM native-image compatible.
- **`server/`** — Scala 3 server (`ba.sake.deder`). Long-running daemon with file watching, concurrent task execution, Zinc compilation, and BSP support. The package `core` has what every other package may use (notifications, paths, errors, utilities), so it must not depend on them. `tasks` has the task engine, `coretasks` the built-in tasks, `project` the project state. `ServerMain` must stay in `ba.sake.deder`: released clients start it by name.
- **`config/`** — the Pkl config schemas, in `config/resources/ba/sake/deder/config/` (bundled as classpath resources, read via `modulepath:/ba/sake/deder/config/...`), and the Java classes generated from them at build time by the [deder-pkl plugin](https://sake92.github.io/deder-plugins/plugins/pkl.html) (configured in `deder.pkl`). `config/test/` holds the `pkl test` suites.
  - The schemas are published as the Pkl package `package://sake92.github.io/deder/pkl/config@<version>` (`config/resources/ba/sake/deder/config/PklProject`); the release workflow (`release.yaml`) publishes it for releases and release candidates: it commits the package metadata to `docs/static/pkl/config@<version>`, served by GitHub Pages at the package URI, and uploads the zip to the GitHub release `config@<version>` (pkg.pkl-lang.org would only redirect X.Y.Z versions, not release candidates). A published version is never replaced: users' lock files pin its checksum. Users declare it in their project's `PklProject` and `amends "@deder/DederProject.pkl"`; plugin schemas depend on it too (`@deder/DederPlugins.pkl`). Pkl resolves one version per major, so from 1.0 a schema change in a minor release must be backward compatible (only additions with defaults, `@Deprecated`).
  - The server evaluates config through `config/PklEvaluators.scala` (project dependencies, resolving `PklProject.deps.json`, the cache in `pkl/` of the global cache directory, `plugin.internal.DederCacheDir`, the same as the client's, `pklHttpRewrites`), and `PklProjectChecks` checks that the resolved config version matches the server.
- **`plugin-api/`** — the stable plugin API, published as `deder-plugin-api` (see "Plugin API" below). Also holds `internal.HashUtils`, the one hashing implementation used by the server and plugins.
- **`deder-common/`** — only what the server and the forked test JVMs (`test-runner/`) share: the forked-test protocol and runner, `WildcardUtils` and a few small utilities. Not published; anything server-only belongs in `server/`.
- **`test-runner/`** — shaded JAR that runs tests in forked JVMs, inside users' test classpaths, so keep its dependencies minimal.
- **`integration/`** — Integration tests that build server+client JARs and exercise real projects in `integration/test/resources/sample-projects/`.
- **`tooling-client/`** — Deder Tooling Protocol client and models (`ba.sake.deder.tooling`), shared by the dashboards.
- **`tui-dashboard/`**, **`web-dashboard/`** — dashboards, built-in tools (`deder tool tui`, `deder tool webui`, see `BuiltinTool`). They ship in the server JAR (not published separately) and run as separate processes on its classpath, reading the server over the Tooling Protocol; they are not server plugins.

### Deder Tooling Protocol code generation

`tooling-protocol/openrpc.json` defines the protocol. The [OpenAPI4s plugin](https://sake92.github.io/deder-plugins/plugins/openapi4s.html)
(configured in `deder.pkl`) generates code from it, with `deder exec -t openapi4sGenerate -m tooling-client -m server`:

- `tooling-client`: the models (`ba.sake.deder.tooling.protocol.models`) and the Ekser client
  (`protocol.clients.ToolingClient`, which `DederToolingClient` extends)
- `server`: its own copy of the models and the Ekser routes (`ba.sake.deder.tooling.generated`); the routes in
  `generated/servers/ToolingServer.scala` are implemented by calling `ToolingHandlers`

To change the protocol: edit `openrpc.json`, generate, then implement new routes in `ToolingServer` and `ToolingHandlers`.
Regenerating keeps manual edits in case classes, sealed traits and route bodies, but rewrites enums. The generator's
`--enumFallback` (`extraArgs` in `deder.pkl`) adds the `@fallback` cases that let the client parse values from a newer
server: `Unknown` in each enum, `UnknownOutputEntry` in `OutputEntry`. The plugin needs server v0.25.0 or newer. A change to a plugin's config in `deder.pkl` reloads the plugins without a server restart, but the reload is a bit slow: give it a moment before checking the result.

## Build System

This project uses Deder to build itself (`deder.pkl` build file). Key commands:

```sh
./scripts/build-jars.sh            # build client, server and test-runner fat JAR (assembly)
deder exec -t test -m server-test  # run unit tests (munit)
./scripts/run-it-tests.sh          # build everything + run integration tests
./scripts/run-it-tests.sh ba.sake.deder.bsp.BspIntegrationSuite  # single IT suite
```

Check out @README.md @CONTRIBUTING.md @docs/content/reference/server-properties.md @docs/content/reference/cheatsheet.md for more details if needed.

## Key Patterns

- prefer running single unit test 
- prefer running single integration test, because they take very long and can be flaky

### Token-efficient CLI usage

- For routine automation, use `deder exec --log-level warning --no-color`; set `NO_COLOR=1` when passing flags is inconvenient. Raise the log level only to diagnose an issue.
- Scope execution to the affected module and task with `-m <module>` and `-t <task>` instead of building the entire project.
- Run tests selectively: `deder exec -t test -m <module>`, `deder exec -t test <suite>`, or `deder exec -t test <suite>#<test>`.
- Use `%` to select related modules or test suites and prefix a selector with `~` to exclude it, e.g. `-m app% -m ~app-test` or `deder exec -t test app.%`.
- Prefer `deder modules`, `deder tasks`, and `deder plan -m <module> -t <task>` to inspect targeted work; use `--format densejson` for compact structured output.
- `deder modules -m <module>` lists only the selected modules; add `--depth-down N` for their dependencies and `--depth-up N` for their dependents, up to N hops.
- If the server won't start, hangs, or the build/IDE behaves oddly, run `deder doctor` first and follow its hints (exits 1 on failure). `deder shutdown && sleep 1` stops a stuck server; logs are in `.deder/logs/server.log`.
- Note: the CLI `--log-level` takes `warning`, but `logLevel` in `.deder/server.properties` takes `WARN` (`WARNING` there silently falls back to `DEBUG`; `deder doctor` flags it).

- To find out why a build is slow, or if a change made Deder slower, record a trace to a file and read it with `jq`: `docs/content/howtos/profile-builds.md`. Use `localPath` to profile a local server build.

User-facing docs for these live in `docs/content/howtos/ai-agents.md` and `docs/content/reference/doctor.md`; keep them in sync when adding CLI flags, output formats, or doctor checks.

### Task DAG
The core abstraction is `Task[T, Deps]` (`server/src/ba/sake/deder/tasks/Task.scala`). Tasks form a typed DAG:
- `ConfigValueTask` — reads from Pkl config, cached by value hash
- `SourceFileTask`/`SourceFilesTask` — tracks source dirs, triggers watch mode
- `CachedTask` — skips re-execution when input hashes match (`metadata.json` in `.deder/out/<module>/<task>/`)
- `TaskBuilder.make[T]("name").dependsOn(otherTask).build { ctx => ... }` — fluent task construction
- Tasks are defined in `coretasks/CoreTasks.scala` (those that only read config in `coretasks/ConfigTasks.scala`, the body of `compile` in `compilation/ModuleCompiler.scala`) and registered via `TasksRegistry`
- **CRITICAL**: Any data class that is a task result type (`T` in `Task[T, Deps, S]`) and contains `DederPath` or `os.Path` fields MUST have a custom `Hashable[T]` instance. The low-priority JSON-based `Hashable` fallback serializes paths as strings — missing actual file/directory content changes. Without a custom `Hashable`, downstream `CachedTask`s will hit stale cache entries because their `inputsHash` (computed from upstream `outputHash`es) never changes. See `CompileResult` for an example of a custom `Hashable` that includes content hashing.
- **CRITICAL (the other direction)**: A task must **never** content-hash its own outputs as cache *inputs*. `Hashable[os.Path]`/`Hashable[DederPath]` hash directory **contents**, so a task must not `dependsOn` any directory it (or a downstream task) writes into. This is a *filesystem* feedback loop, **not** a graph cycle — the DAG stays acyclic, so cycle detection won't catch it — and it makes the task never cache-hit plus re-hash a large output tree (e.g. ~14k `.class` files) on every build, including no-ops. If you need an output path at execute time (e.g. the module's own classes dir on the compiler classpath for javac annotation processing), **derive it** in `execute` (`ctx.out / os.up / "classes"`), do not `dependsOn` it. Build outputs live under `.deder/out/<module>/<task>/`; a content-hashed input pointing inside that tree is the smell. See `CONTRIBUTING.md` → "Anti-pattern: never content-hash a task's own outputs".

### Cache compatibility decisions

- Cached tasks default to `cacheVersion = 0`, preserving existing cache keys. When changing a task's output incompatibly or changing its implementation significantly enough to make cached results unsuitable, set or bump `.withCacheVersion(n)`. Do not bulk-version unchanged tasks or invalidate caches merely because Deder was upgraded.
- Cache copies/restores must be complete. Deder deliberately does not validate cached artifact presence or contents on cache hits. If outputs are manually deleted or a restore is incomplete, the user must clean/rebuild; do not add output manifests or existence checks. See `docs/content/reference/caching.md`.

### Task Execution Flow
1. `TasksResolver` builds a JGraphT `SimpleDirectedGraph[TaskInstance, DefaultEdge]` from modules × tasks
2. `ExecutionPlanner` computes topologically-sorted execution stages (shown by `deder plan`)
3. `TasksExecutor` starts each task as soon as its own dependencies are done (stages are not barriers), on virtual threads, with per-`TaskInstance` locking. A task that reads another task's output must `dependsOn` it: nothing else orders them

### Configuration
- Project config: `deder.pkl` (`amends "@deder/DederProject.pkl"`, from the Deder config Pkl package declared in `PklProject`; its source is `config/resources/ba/sake/deder/config/DederProject.pkl`)
- Server config: `.deder/server.properties` (logLevel, maxInactiveSeconds, ...). `bspEnabled` is in `deder.pkl`
- Config classes are **generated Java code** (`.deder/out/config/pklJavaCodegen/`) — modify the schema in `config/resources/ba/sake/deder/config/` and they are regenerated on the next build

### Module Types
`ModuleType` enum: `JAVA`, `SCALA`, `SCALA_JS`, `SCALA_NATIVE`, each with a `_TEST` variant. Task availability is filtered by `supportedModuleTypes` on each task.

### Client-Server Protocol
CLI communication uses newline-delimited JSON over Unix sockets. Message types are in `cli/CliClientMessage.scala` and `cli/CliServerMessage.scala`. BSP uses JSON-RPC via `bsp4j` / `lsp4j`.

### Paths
`DederPath` wraps project-root-relative `os.SubPath`. Always resolve to absolute via `.absPath`. The project root is set via `DederGlobals.projectRootDir` (from system property `DEDER_PROJECT_ROOT_DIR`).

### Code health
[Codeps](https://github.com/sake92/codeps) finds dependency cycles and hubs in the server: `./scripts/code-health.sh` adds a snapshot to `.codeps/server.ndjson` and generates the [code health page](https://sake92.github.io/deder/code-health/). The docs workflow generates the page when it deploys the docs (docs changes on `main`, releases, manual runs), so it can lag behind `main`. Commit a snapshot of `main` only after a release or a big refactor, not in every PR. The full report is in `.codeps/out/` (not committed). Don't add cycles between files or packages.

## Conventions

- **Scala 3.9.0 LTS** (keep Scala on the LTS line for future updates) with `os-lib` for filesystem ops, `tupson` for JSON serialization, `mainargs` for CLI parsing
- **Logging**: `StrictLogging` trait from scala-logging (backed by Logback)
- **OpenTelemetry**: tracing spans wrap BSP/CLI requests (`OTEL.TRACER`, see `OTEL.scala`). Use `traced()` / `javaFuture()` wrappers in BSP server. The jq script in `docs/content/howtos/profile-builds.md` reads the task spans (`task.dependsOn`, `task.fromCache`), keep it working when changing them
- **Test framework**: munit for both unit and integration tests
- **Examples**: `examples/` contains working sample projects (multi-module, cross-platform, ScalaJS, etc.). Each has a `reset.sh` that copies the server JAR and runs `deder bsp install`
- **Git**: Do not commit anything without explicit user permission
- **Git**: See the `## Git Worktree` section at the top of this file — always use worktrees for code changes

## Output Layout

All build artifacts go under `.deder/out/<moduleId>/<taskName>/`. Cache metadata is in `metadata.json` per task. Server logs go to `.deder/logs/`.

## Testing

- Keep `server-test` configured with `testParallelism = 1` in `deder.pkl`: suites mutate JVM-wide state such as `DEDER_PROJECT_ROOT_DIR`. Concurrent suites can overwrite or clear another suite's root, causing spurious cache misses and project-load failures. Separate JVM forks (`maxTestForks`) may still run in parallel; passing on a machine with many forks does not prove suites are safe to overlap within one JVM.

- Before making a release and after substantial changes, validate the [early-access release](https://github.com/sake92/deder/releases/tag/early-access) containing those changes on this repository or another real Deder project. Start with a clean compile without reusing `.deder/` outputs or analysis caches, run relevant tests and assemblies, then exercise representative workflows (for example, a no-op rebuild and an incremental rebuild after a source edit). Resolve regressions before releasing.
- For major changes affecting compilation or bundling, use the newly built Deder artifacts to build the Deder repository itself in a clean directory without reusing `.deder/` outputs or analysis caches. Regenerate config bindings, compile all modules, and build the client, server, and test-runner assemblies.

**Make a change work in a real/example project FIRST, then write the tests.** When fixing behavior (especially caching/incremental/build-graph changes), build the server and verify the actual behavior against an `examples/` scenario (or another real project) — confirm it does what you intended — *before* writing or tuning integration tests. Don't iterate on a test harness to infer whether the fix works; prove it in a real project, then encode that as a test. (A loose `String.contains` assertion or harness quirk can give false greens — e.g. `"...for compile"` matches `compilerJars`/`compileOnlyDeps`.)

Check @CONTRIBUTING.md for technical details, how to test server, client, test-runner changes locally.  

Use "deder shutdown && sleep 1" to kill the server.  
Never run `deder shutdown --all` unless the user asks for it: it stops the servers of all projects and worktrees, including builds of other agents.

You can use one of @examples/ scenarios to test changes, just make sure to revert when you finish testing.

You can clean results/cache/metadata per task and per module with "deder clean -m mymodule -t mytask".  
Or leave out both to clean everything.

Keep integration test classes rather small, because then it is easier to run them one by one.  
Run minimal affected integration tests, rarely all of them.

Never run `deder` directly inside `integration/test/resources/sample-projects/**`. Those directories are shared fixtures, and Deder creates runtime artifacts in `.deder/` (including Unix sockets) that can pollute later tests. Always copy the fixture to `tmp/` first via `withTestProject` / `stageTestProject` or an equivalent temp staging helper, and when copying fixtures ignore any existing top-level `.deder/` directory instead of propagating it.

## Plugin API (`plugin-api/`, published as `deder-plugin-api`)

Plugins are compiled against `deder-plugin-api` and run on newer servers, so this module is kept small and binary compatible (see https://docs.scala-lang.org/overviews/core/binary-compatibility-for-library-authors.html):

- After changing it, run `deder exec -t mimaReportBinaryIssues -m plugin-api` (CI does too): [MiMa](https://sake92.github.io/deder-plugins/plugins/mima.html) compares it with the last final release, set in `previousVersions` in `deder.pkl`. Fix the problems it finds; only for a deliberate break, add the printed filter to `backwardIssueFilters` under that version. After a final release, update `previousVersions` and remove the older filters.
- It contains only the `ba.sake.deder.plugin` package and depends only on `config`, tupson, os-lib and commons-codec (for BLAKE3 hashing). The task engine, `ServerNotification` etc. live in the server; `server/src/ba/sake/deder/pluginhost/PluginApiBridge.scala` adapts plugin tasks to internal tasks.
- No case classes and no default arguments in public API. Data types are `final class`es with a private constructor, `apply` with the required fields, `withX` methods and a hand-written `toString`; they extend `internal.DataClass`, which implements `equals`/`hashCode` from their `fields`. Methods that plugins call with several parameters or options take a request class (`TestRequest`, `CompileRequest`), so options can be added. Builder options are `withX` methods.
- Traits Deder implements (`PluginContext`, `TaskContext`, `CoreTasks`, `Logger`, ...) may get new methods. `DederPlugin`, which plugins implement, only gets new methods with a default body.
- A `CoreTasks`/`ScalaJsTasks`/`ScalaNativeTasks` task that builds something returns an API class (`CompileResult`, `JsLinkOutput`), so fields can be added later. Config values and path lists stay plain. Any field added must be covered by the internal task's result hash, otherwise cached plugin tasks see stale values.
- Name every `given` (anonymous givens get compiler-generated names that change with the type).
- Expose plain types (`os.Path`, `String`, API classes), never internal ones (`DederPath`, the server's own `CompileResult`, coursier, zinc, Pkl).
- Anything a plugin must not use but the server needs goes in `ba.sake.deder.plugin.internal`, marked `private[deder]` (the narrowest qualifier the server can still see; it stays public in bytecode, so MiMa filters `internal.**`). Case classes are fine there: only plugin-api itself and the server link against them, and both come from the same server version at runtime. Helpers used by one API class stay `private` in its companion (e.g. `Dependency.DependencyJson`).
- No `inline` methods in the public API that touch internals: an inline body is copied into the plugin's bytecode, which turns internals into binary API.
- Add a built-in task to `CoreTasks` only when a plugin needs it: each one is a compatibility promise.

## Tool Workers (Scala.js / Scala Native)

Linkers and test adapters are loaded per module version by `IsolatedWorkerLoader` (`ScalaJsWorkerLoader`, `ScalaNativeWorkerLoader`). The worker classes ship in the server JAR, compiled against `baselineVersion` (= `versions.scalaJs` / `versions.scalaNative` in `deder.pkl`), but run against whatever tools version the module needs.

- **Scala Native must link with the module's exact version** (`exactVersion = true`). The linker references runtime symbols that only the same version's `nativelib` has: linking a 0.5.10 module with the 0.5.13 linker fails with "Unreachable symbols found" (`Thread$.scalanative_externalThread_adopt`). It happened to work with 0.5.12, which is how the bump slipped through.
- **Scala.js may use the newer baseline linker** for older modules: its linker reads older IR, and its test adapter works with older test bridges (verified with 1.16–1.21 against 1.22).
- **The worker may only call APIs that exist in every supported tools version**, or call newer ones only when needed. The JVM resolves a method on its first call, so guard newer settings: apply them only when the user set them, and turn `NoSuchMethodError` into a clear "requires X or newer" error (see `ScalaNativeWorkerImpl.newerSetting`). Use the oldest API available, e.g. `Build.buildCached` (all 0.5.x), not `buildCachedAwait` (0.5.8+). To compare APIs across versions, run `javap` on the tools JARs from Maven Central.
- **When bumping a baseline**, test an example on an older version than the new baseline (link, run, test), not only on the baseline. The `scalanative` and `cross` fixtures deliberately pin an older Scala Native version than the baseline, so the old-version path stays covered: don't bump them along with the baseline. All Scala.js fixtures currently use the baseline.

## JarJar Shading (`jarjar-abrams`)

Assembly shading is configured via `shadeRulesFile` on a module in `deder.pkl`.  
The rules file uses standard jarjar directives (`rule`, `keep`, `zap`).  
Implementation: `PublishTasks.scala` reads the config → `JarUtils.scala` calls `Shader.parseRulesFile` + `Shader.shadeFile`.

### Critical pitfalls learned from shading the test-runner

1. **`keep` drops unreachable classes — NOT a "preserve" directive.**  
   In jarjar-abrams, `keep` marks classes as roots for dependency analysis; all classes not reachable from roots are **discarded**. Use a no-op `rule` to protect classes from renaming: `rule sbt.** sbt.@1`.

2. **Jarjar rewrites ALL bytecode references matching any rule pattern**, even for classes not in the JAR itself (e.g. `java.lang.Object`).  
   Always add no-op rules for JDK packages BEFORE any shade rules:
   ```
   rule java.** java.@1
   rule javax.** javax.@1
   ```
   The test-runner's `scala.**` is shaded on purpose: it shares a JVM with the project's tests, which must see the
   project's own Scala library. Only `sbt.testing.*` (and `org.scalatools.testing.*`) may stay unshaded.

3. **Broad wildcard patterns (`*.**`) cause `ArrayIndexOutOfBoundsException`** in jarjar-abrams' `ScalaSigAnnotationVisitor` when rewriting Scala signature annotations.  
   Use targeted package-specific rules (`ba.sake.tupson.** → shaded.ba.sake.tupson.@1`) instead of catch-all patterns.

4. **Tupson's `@type` discriminator uses simple names** (e.g. `"ForkStarted"`, not FQCN), so the JSON protocol is unaffected by shading.  
   Bytecode references to renamed classes are rewritten, but string literals (including tupson's `@type` values) are not.

5. **The `mainClass` in `deder.pkl` and the server's hardcoded main-class string must match the post-shading name.**  
   The `ForkedTestOrchestrator` (in the unshaded server JAR) must reference the shaded main class name when spawning forked test JVMs.
