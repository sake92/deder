---
layout: reference.html
title: Testing
---

# Testing

## Tasks

Deder provides two test tasks for JVM modules (`java-test`, `scala-test`):

| Task | Command | Execution |
|---|---|---|
| `test` | `deder exec -t test` | Forked JVM(s) — isolated, safe for CI |
| `testInMemory` | `deder exec -t testInMemory` | In-process (same JVM as server) — fast, no startup overhead |

Use `test` (forked) for CI and when tests rely on isolation (static state, `System.setProperty`, shared ports). Use `testInMemory` during development for a faster feedback loop.

> ScalaJS and Scala Native only have `test` — they use their own runners and are unaffected by this split.

## Selecting tests

Pass suite or test selectors to run only some tests:

```sh
deder exec -t test example.MySuite         # one suite
deder exec -t test example.MySuite#test1   # one test
deder exec -t test example.%               # suites matching a prefix
```

A selector usually matches suites in only some of the test modules, which is fine.
But if a selector matches no test in **any** module, the run fails with
`No tests matched selector(s): ...`, so a mistyped suite name in CI doesn't pass silently with 0 tests.

## Modules without tests

When you run all tests and a module has classes, but none of them is a test, the summary shows `NO TESTS FOUND` for it, instead of `PASSED`.
Usually its test framework is missing in `deps`, or in `testFrameworks` if Deder doesn't know the framework.
The run still succeeds, because some test modules only have helpers for others.

A module without any classes shows `NO TESTS`. If no module has tests, the whole run shows `NO TESTS FOUND`: check `root` and `sources` of the test modules.

## Nested JUnit classes

- **JUnit 4**: nested classes run only when their outer class runs them, e.g. with `@RunWith(Enclosed.class)`. This is the same as in sbt and Maven.
- **JUnit 5**: `@Nested` classes run as a part of their outer class. Static nested classes with tests run on their own, like in sbt.
  Maven skips them by default. To skip one, exclude it: `deder exec -t test % '~example.MyTest$Fixture'`.

## Rerunning failed tests

```sh
deder exec -t test --failed                  # only the tests that failed before, in all modules
deder exec -t test --failed -m app-test      # in one module
deder exec -t test --failed example.%        # of matching suites
deder exec -t test --failed --watch          # after each change, until none are left
```

A failed test is remembered until it passes, also when you run other tests in between.
Run all tests again before you rely on the result: `--failed` doesn't notice that a change broke a test that passed before.

- If there is nothing to rerun in a module, no tests run in it and it passes.
- If the tests of a module never ran (or were cleaned), all of them run.
- If a remembered test isn't found anymore, e.g. because it was renamed, the run fails. Run all tests, or its whole suite, to forget it.
- Some frameworks (utest, weaver, specs2 for tests in a section) can't run a single test, so its whole suite runs.

The `test` and `testInMemory` tasks remember their failures separately, in `.deder/out/<module-id>/<task>/failed-tests.json`.

## Framework arguments

Test task arguments before a literal `--` select suites or tests. Arguments after it
are passed unchanged to each test framework. For example, MUnit supports tag filters:

```sh
deder exec -t test -m app-test example.MySuite -- --exclude-tags=Slow
```

When selecting all suites, use two separators: `exec` consumes the first leading
`--`, and the test task uses the second to begin framework arguments:

```sh
deder exec -t test -m app-test -- -- --include-tags=Slow
```

The same syntax applies to `testInMemory`, Scala.js and Scala Native test tasks.
With no test-task separator, arguments retain their existing suite/test selector
meaning. Framework arguments apply to every framework used by a module; the
framework defines which options it accepts.

---

## JUnit XML reports

Deder can emit standard JUnit XML reports for any test module. Reports are opt-in and use the common CI-friendly layout of **one file per executed suite/class**:

```pkl
testTemplate = (template.asTest()) {
  junitXmlReport {
    enabled = true
    // outputDir = "build/test-results" // optional, relative to the module root
  }
}
```

If `outputDir` is not set, Deder writes reports under the task output directory:

```text
.deder/out/<module-id>/<task>/reports/junit/TEST-<suite>.xml
```

Examples:

- JVM forked tests: `.deder/out/<module-id>/test/run-<id>/reports/junit/`, a new directory for each run
- JVM in-memory tests: `.deder/out/<module-id>/testInMemory/reports/junit/`
- Scala.js / Scala Native tests: `.deder/out/<module-id>/test/reports/junit/`

This matches what CI systems typically expect, so you can upload reports with a glob such as:

```text
.deder/out/**/reports/junit/TEST-*.xml
```

---

## Execution modes

Deder supports three independent parallelism knobs that compose together (forked `test` task only).
To choose the values for your tests, see [Running tests in parallel](/howtos/parallel-tests.html).

### Serial execution

To run test classes one at a time inside a single forked JVM (same behaviour as sbt's `Test / testForkedParallel = false` and Mill's `testForked`), set both to `1`:

```pkl
testTemplate = (template.asTest()) {
  maxTestForks    = 1
  testParallelism = 1
}
```

### Intra-JVM thread parallelism (`testParallelism`)

`testParallelism` controls how many test **classes** run concurrently inside one JVM using a fixed thread pool. Framework-level parallelism (JUnit Jupiter `@Execution(CONCURRENT)`, ZIO Test, weaver, etc.) is independent and unaffected.

```pkl
testTemplate = (template.asTest()) {
  testParallelism = 8   // up to 8 test classes at once in the same JVM
}
```

Valid range: `0`–`256`, `0` (default) = all CPU cores.

#### JUnit 5 and newer

The `test` task runs all JUnit classes of a test JVM in one JUnit Platform launch, like Maven and Gradle.
`testParallelism` is then the parallelism of JUnit itself, so `@Isolated` and `@ResourceLock` work across classes.

If the project configures `junit.jupiter.execution.parallel.*`, in `junit-platform.properties` or as `-D` in `jvmOptions`,
those settings are used instead of `testParallelism`.

Framework arguments other than `--include-tags=`, `--exclude-tags=` and `-v` are handled by `jupiter-interface`, which starts
a launch for each class. `@Isolated` then has no effect across classes, so set `testParallelism = 1` if tests need it.
The same goes for `testInMemory`.

### Multi-fork parallelism (`maxTestForks`)

`maxTestForks` spawns multiple forked JVMs for the same module. Test classes are distributed across forks upfront using **LPT (Longest-Processing-Time) bin packing**: the slowest known class is placed first, spreading work as evenly as possible. Effective fork count is `min(maxTestForks, discoveredTestClasses)` — Deder never spawns an empty fork.

```pkl
testTemplate = (template.asTest()) {
  maxTestForks = 4   // up to 4 forked JVMs for this module
}
```

Multi-fork and `testParallelism` compose: each of the N forks independently runs up to `testParallelism` classes in parallel.

Valid range: `0`–`64`, `0` (default) = all CPU cores.

### Server-wide fork cap (`maxConcurrentTestForks`)

The `maxConcurrentTestForks` field in `deder.pkl` caps the total number of live forked JVMs across **all** concurrent test tasks. Per-module `maxTestForks` is capped by this value.

```pkl
maxConcurrentTestForks = 16   // 0 = auto-detect (Runtime.availableProcessors())
```

### Summary

| Setting | Scope | Default | Effect |
|---|---|---|---|
| `testParallelism` | Per module (Pkl) | `0` (all CPUs) | Test classes run concurrently per forked JVM |
| `maxTestForks` | Per module (Pkl) | `0` (all CPUs) | Forked JVMs per module |
| `maxConcurrentTestForks` | Project-wide (`deder.pkl`) | `0` (all CPUs) | Hard cap on total live forks |

Example: `maxTestForks=4`, `testParallelism=8`, `maxConcurrentTestForks=16` — up to 4 JVMs for the module, each running 8 class threads, server allows at most 16 forks total across all modules.

---

## Working directory

Tests run by the `test` task start in the `root` of their test module, like in Maven and Gradle.
So `Path.of("src/test/resources/data.json")` works in a module with the `maven` layout.
With the default layout the root of the test module is its `test` folder, e.g. `common/test`.

To start them in the root of the project, like sbt does when tests aren't forked, set `testWorkingDir`:

```pkl
testWorkingDir = "project" // default is "module"
```

For a test in `common/test`, the path `data/input.json` then means:

| `testWorkingDir` | File |
|---|---|
| `"module"` | `common/test/data/input.json` |
| `"project"` | `data/input.json` |

It can be set in the main module too, test modules made with `asTest()` inherit it.

Relative paths in `jvmOptions` (e.g. `-javaagent:lib/agent.jar`) start from the same directory.
`testInMemory` runs in the server's JVM, so it uses the server's working directory.

---

## Test history

Deder records how long each test class took in `.deder/out/<module-id>/test/test-history.json`, to spread the classes evenly
across the forks. You can delete it anytime.
