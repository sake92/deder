---
layout: howto.html
title: Coming from Maven
---

# Coming from Maven

What works differently in Deder, found by importing real open source projects.
To move a build to Deder, see [Import a Maven project](/howtos/import-maven.html).

## More tests run than in Maven

`mvn test` runs only classes with names like `FooTest`, `TestFoo`, `FooTests` or `FooTestCase`. `FooIT` classes are
integration tests, which usually run in `mvn verify`.

Deder runs every test class it finds. To leave out the integration tests:

```shell
deder exec -t test % '~%IT'
```

## Tests fail only sometimes

Maven runs test classes one after another by default, so they can share files, ports or static state without anyone
noticing. Deder runs them in parallel, in several JVMs. To run the classes of a module one by one:

```pkl
testParallelism = 1
maxTestForks = 1
```

See [Running tests in parallel](/howtos/parallel-tests.html).

## Another version of a library is used

Two of your dependencies need different versions of `core`:

```
app → a → core 2.0
app → b → c → core 3.0
```

Maven takes the version closest to your module, 2.0. Deder takes the highest, 3.0, like sbt usually does.
See what you got with `deder exec -t depsTree`, and [force a version](/howtos/dependencies.html#how-to-force-the-version-of-a-library) if needed.

## Code for Java 8 uses newer Java classes

```xml
<source>8</source>
<target>8</target>
```

Javac then writes class files for Java 8, but still lets you call methods that Java 8 doesn't have, and hidden classes like
`sun.misc.Unsafe`. `<release>8</release>` doesn't.

`javaVersion` in Deder is like `release`, so code that relied on this fails with "cannot find symbol". If you need it, use
the javac options instead of `javaVersion`:

```pkl
javacOptions { "-source" "8" "-target" "8" }
```

The import does this if it finds such hidden classes in the code.

## A released JAR of my own library is missing

Guava's tests use Jimfs, which itself needs a released Guava. That JAR isn't on the classpath, because `guava` is a module
of the build. Maven, sbt and Deder all do this, based on the published name of the module (`groupId` and `artifactId`).
See [the example](/howtos/dependencies.html#what-if-a-dependency-needs-a-library-that-is-a-module-in-my-build).
