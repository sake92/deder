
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
the client uses the latest release, or early-access if it can't look that up. To pin one, set e.g. `version=v0.28.0` in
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
compiles and tests them, weekly or manually. The projects are listed in `scripts/real-projects.json`, with the number of
tests that must pass at least (`minTests`); update it together with `commit`. To run one locally (needs `jq`, and `mvn`
or `sbt`):

```shell
./scripts/build-jars.sh
./scripts/test-real-project.sh spring-petclinic
```

To work on Windows support without a Windows machine, run only the Windows tests on your branch, optionally one suite:

```shell
gh workflow run ci.yaml --ref my-branch -f windows-only=true -f windows-suite=%.MySuite
```

---


## Plugin development

For a public overview of what plugins are and how to write one, see the
[Plugins how-to](https://sake92.github.io/deder/howtos/plugins.html).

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
