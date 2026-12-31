---
layout: howto.html
title: Coming from sbt
---

# Coming from sbt

What works differently in Deder, found by importing real open source projects.
To move a build to Deder, see [Import an sbt project](/howtos/import-sbt.html).

## A test can't find a file

A test in the module `core` opens `File("data.txt")`. Which file is that in sbt? It depends on `fork`:

| `build.sbt` | Tests run in | File |
|---|---|---|
| `Test / fork := false` (default) | sbt's own JVM, started in the project root | `data.txt` |
| `Test / fork := true` | a new JVM, started in the module | `core/data.txt` |

The `test` task in Deder always runs tests in new JVMs, and the directory is a separate setting:

```pkl
testWorkingDir = "module"   // default
testWorkingDir = "project"  // like sbt without fork
```

The import sets it for you. See [Working directory](/reference/testing.html#working-directory).

## JVM options of tests did nothing

```scala
Test / javaOptions += "-Xmx4g"
```

sbt ignores this unless `Test / fork := true`, because the tests run in sbt's own JVM. In Deder, the `test` task always uses `jvmOptions`:

```pkl
jvmOptions { "-Xmx4g" }
```

The import leaves out options that sbt ignored. If you want them, add them to the test module.

`testInMemory` is like sbt without `fork`: it runs tests in the server's JVM, so it ignores `jvmOptions` and `testWorkingDir`.

## What does `optional->compile` mean?

```scala
lazy val app = project.dependsOn(json % "optional->compile")
```

`app` can use the code of `json`, but modules that depend on `app` don't get `json` from it. Deder doesn't have optional
module dependencies, so the import writes a normal one:

```pkl
moduleDeps { json }
```

Modules that depend on `app` get `json` too.

## "Conflicting dependencies"

Two libraries can want versions of a third one that don't fit together, for example:

```
com.google.inject:guice:5.1.0 or [4.0,5.0) wanted by ...
```

sbt ignores the range and uses 5.1.0, Deder stops with this error. To get the same as in sbt, choose the version yourself:

```pkl
forcedVersions {
  "com.google.inject:guice:5.1.0"
}
```

See [How to force the version of a library?](/howtos/dependencies.html#how-to-force-the-version-of-a-library).

## Tests fail only sometimes

sbt runs test classes in parallel in one JVM, or one after another if `fork := true`. Deder runs them in parallel in several
JVMs. So tests that share files, ports or static state can start failing. To run the classes of a module one by one:

```pkl
testParallelism = 1
maxTestForks = 1
```

See [Running tests in parallel](/howtos/parallel-tests.html).

## A released JAR of my own library is missing

Guava's tests use Jimfs, which itself needs a released Guava. That JAR isn't on the classpath, because `guava` is a module
of the build. Maven, sbt and Deder all do this, based on the published name of the module (`groupId` and `artifactId`).
See [the example](/howtos/dependencies.html#what-if-a-dependency-needs-a-library-that-is-a-module-in-my-build).
