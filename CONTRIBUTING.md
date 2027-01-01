
## Building locally

Build the server and client:
```shell
deder exec -t assembly -m server

# client executable JAR
deder exec -t assembly -m client
# or as native client
deder exec -t graalvmNativeImage -m client

# AND PUT CLIENT IN PATH !!! for example:
cp .deder/out/client/assembly/out.jar /usr/local/bin/deder
cp .deder/out/client/graalvmNativeImage/native-executable /usr/local/bin/deder

# then you can run commands:
cd examples/multi
# start from clean state, copy the server JAR etc
./reset.sh
```

This repo's `PklProject` uses its own config schema (`config/`), so it doesn't say which server version to build with:
the client uses the latest release, or early-access if it can't look that up. To pin one, set e.g. `version=v0.29.0` in
`.deder/server.properties`, as CI does (`.github/actions/setup-deder`).

For local development, use `localPath` in your project's `.deder/server.properties` to point to your local server build:

```properties
# .deder/server.properties
localPath=/path/to/your/deder/.deder/out/server/assembly/out.jar
testRunnerLocalPath=/path/to/your/deder/.deder/out/test-runner/assembly/out.jar
```

**Note:** When using localPath or testRunnerLocalPath, the global artifact cache is bypassed - the artifact is copied directly without caching.
This ensures you're always testing your latest local build (no need to copy JARs manually, client will do it).
The `early-access` version also skips caching to ensure you get the latest pre-release features.

----

## Running unit tests on server
deder exec -t test -m server-test

## Running unit tests on deder-common
deder exec -t test -m deder-common-test

## Running unit tests on client
deder exec -t test -m client-test

## Running integration tests

This will build the server and client, and run the integration tests:

```shell
# run all
./scripts/run-it-tests.sh
# run the regular-CI subset (exclude tests tagged Slow)
./scripts/run-it-tests.sh -- -- --exclude-tags=Slow
# run only tests tagged Slow
./scripts/run-it-tests.sh -- -- --include-tags=Slow
# or select a suite from either integration module
./scripts/run-it-tests.sh ba.sake.deder.PluginIntegrationSuite
```

The script forwards its arguments unchanged to Deder for both integration modules.
Without arguments, it runs everything. Two environment variables narrow it down:
`DEDER_IT_MODULES=bsp-integration-test` runs one module, and `DEDER_IT_SKIP_BUILD=true` reuses the JARs already built.

`RelocationSuite`, `ConfigCacheIntegrationSuite` and `NewProjectPlatformsSuite` tag all their tests `Slow`.

### In CI

`.github/workflows/ci.yaml` builds the JARs once, then runs the integration tests in parallel groups, without the
`Slow` ones:

- `bsp`: the `bsp-integration-test` module
- `platforms`: the suites listed in the workflow (Scala.js, Native, import, publish, plugins...)
- `core`: every other suite, so a new one runs here by default

`CI Full` (`.github/workflows/ci-full.yaml`) runs the same workflow with the `Slow` tests, daily at 03:17 UTC or manually.

`Real projects` (`.github/workflows/real-projects.yaml`) imports a few open source projects at fixed commits, then
compiles and tests them, weekly or manually, and in pull requests that change the import: only the projects affected by
the change, see `scripts/select-real-projects.rb`. The projects are listed in `scripts/real-projects.yaml`, with the number of
tests that must pass at least (`minTests`), and small edits (`tweaks`) for what the import can't do yet. To run one locally
(needs `jq`, `ruby`, and `mvn` or `sbt`):

```shell
./scripts/build-jars.sh
./scripts/test-real-project.sh spring-petclinic
```

It fails when the import makes a different build than the one stored in [`examples/real-world`](examples/real-world).
After an intended change, update it with `./scripts/test-real-project.sh --update-build spring-petclinic`.
Use JDK 25 for that, like CI: some builds have other options on newer JDKs.

`ruby scripts/count-original-tests.rb spring-petclinic` counts the tests that the project's own build runs, for the table in
[`examples/real-world`](examples/real-world/README.md). The `Original tests` workflow does it for all projects, manually.

To work on Windows support without a Windows machine, run only the Windows tests on your branch, optionally one suite:

```shell
gh workflow run ci.yaml --ref my-branch -f windows-only=true -f windows-suite=%.MySuite
```

---


## How caching works

For users this is described in [Task caching](docs/content/reference/caching.md).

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

### Task implementation versions

`CachedTaskBuilder.withCacheVersion(n)` sets a task-specific implementation version. The default, `0`, preserves the original cache-key calculation and existing entries. Nonzero versions are included in the input hash; changing the version invalidates that task's stored result. Deder's release/build version is not part of this key.

Downstream invalidation continues to follow dependency output hashes. A task whose output identity includes its input hash, such as `compile`, propagates the version change through that identity; an unchanged value-based result can remain reusable downstream.

---

## Plugin development

For how to write a plugin, see
[Write a plugin](https://sake92.github.io/deder/howtos/write-plugin.html).

This section covers contributor-level concerns: what to do when the plugin API or the
shared Pkl schema changes.

### Rebuilding after `plugin-api` changes

If you modify anything under `plugin-api/` or `config/`, publish both modules to your
local `.m2` repository before building dependent modules or running integration tests:

```shell
deder exec -t publishLocal -m config -m plugin-api
```

This publishes the `config` and `plugin-api` modules locally.

Check that plugins compiled against the last release still work with the new `plugin-api`:

```shell
deder exec -t mimaReportBinaryIssues -m plugin-api
```

After a final release, set `previousVersions` of the MiMa plugin in `deder.pkl` to it, once it is on Maven Central.

### Config schemas and bindings

The Pkl schemas live in `config/resources/ba/sake/deder/config/`, where the server reads them as classpath resources.
They are also published as the Pkl package `deder/config` (see its `PklProject`); to try schema changes in another
project without publishing, use a local dependency in its `PklProject`:
`["deder"] = import("/path/to/deder/config/resources/ba/sake/deder/config/PklProject")`. The Java classes for them are generated at build time by the
[deder-pkl plugin](https://sake92.github.io/deder-plugins/plugins/pkl.html), so there is nothing to regenerate
or commit: edit the schema and build. Run the schema tests with `pkl test config/test/DederProjectTest.pkl`.

### Testing plugin integration

After publishing locally and rebuilding the server (see *Building locally* above), you can
smoke-test a plugin by pointing one of the `examples/` projects at your local server build
via `localPath` in `.deder/server.properties` and wiring up a test plugin via its `deps` in
`deder.pkl`.

Automated integration tests for plugin behaviour live under `integration/`; run a single
suite with:

```shell
./scripts/run-it-tests.sh ba.sake.deder.PluginIntegrationSuite
```
