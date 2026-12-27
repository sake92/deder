---
layout: howto.html
title: Running tests in parallel
---

# Running tests in parallel

By default, Deder runs the test classes of a module in parallel, on all CPU cores, with two settings:

- `testParallelism`: test classes running at the same time in one JVM
- `maxTestForks`: test JVMs the module's test classes are split across (`test` task of JVM modules)

This is fast, but tests that share mutable state (static fields, `System.setProperty`, security providers, etc.) can get flaky. sbt and Mill run test classes one after another by default, so check this first if tests that passed there fail with Deder.

To run test classes serially, set both to `1`:

```pkl
// deder.pkl — example for a Scala test module
testTemplate = (template.asTest()) {
  testParallelism = 1
  maxTestForks = 1
  // ...
}
```

`testParallelism` is supported on:

- `JavaTestModule`
- `ScalaTestModule`
- `ScalaJsTestModule`
- `ScalaNativeTestModule`

Both default to `0`, all CPU cores. The valid range is `0` to `256` for `testParallelism`, and `0` to `64` for `maxTestForks`.

## When is it safe to run in parallel?

Leave `testParallelism` above `1` only if **all** of the following hold for the module:

- No tests mutate static fields, system properties, security providers, default locale/timezone, or other JVM-global state.
- No tests write to shared temp files or shared ports.
- Test frameworks that do their own intra-class parallelism (JUnit Jupiter `@Execution(CONCURRENT)`, ZIO Test, weaver, etc.) still work; the `testParallelism` knob controls **class-level** concurrency only — framework-level parallelism is independent.

If unsure, set it to `1`: a flaky test costs more than the few seconds saved.

## When should I set it to 1?

- Legacy code with static singletons, caches, or process-level shared state.
- Tests with side effects on shared infrastructure (DB connections, mock servers on fixed ports).
- CI environments where reproducibility is more important than wall-clock time.

## Threads or JVMs?

Threads in one JVM (`testParallelism`) share its startup cost, and its global state.
Separate JVMs (`maxTestForks`) are isolated from each other, but each one takes time to start and has its own heap.
So for tests that change JVM-global state, set `testParallelism = 1` and keep `maxTestForks` above `1`.
Tests that share something outside the JVM (ports, databases, files) need both set to `1`.

See [Testing](/reference/testing.html#execution-modes) for details, and for `maxConcurrentTestForks`, the limit for the whole project.
