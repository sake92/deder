---
layout: howto.html
title: Coming from Scala CLI
---

# Coming from Scala CLI

What works differently in Deder, found by importing real open source projects.
To move a build to Deder, see [Import a Scala CLI project](/howtos/import-scala-cli.html).

## Directives do nothing

```scala
//> using dep com.lihaoyi::os-lib:0.11.6
```

To Deder that's only a comment. The import copies most directives to `deder.pkl`, and from then on you change them there:

```pkl
deps { "com.lihaoyi::os-lib:0.11.6" }
```

## My tests moved

Scala CLI finds tests by name, so `Foo.test.scala` can be next to `Foo.scala`. In Deder, main and test code are in separate
directories. `deder import --move-files` moves the files:

```
src/IntervalTree.test.scala -> test/IntervalTree.test.scala
```

## The project uses another Java version

```scala
//> using jvm temurin:17
```

Scala CLI downloads that Java. Deder doesn't download Java and the import leaves this out, with a warning, so the code runs
on the Java that runs Deder. To use another one, install it and set its path:

```pkl
javaHome = "/path/to/jdk-17"
```

Tests need Java 17 or newer.

## `value cli is not a member of scala`

```scala
//> using buildInfo
```

With this, Scala CLI generates the object `scala.cli.build.BuildInfo`. Deder doesn't, so code that imports it doesn't compile.
Use the [Build Info plugin](https://sake92.github.io/deder-plugins/plugins/build-info.html), which generates a similar object,
and change the code that uses it. Or write the object yourself:

```scala
package scala.cli.build

object BuildInfo {
  val projectVersion: Option[String] = Some("0.1.0")
}
```

## Tests fail only sometimes

Scala CLI runs test classes one by one in one JVM. Deder runs them in parallel in several JVMs. So tests that share something,
like a `SparkSession`, can start failing. To run the classes of a module one by one:

```pkl
testParallelism = 1
maxTestForks = 1
```

See [Running tests in parallel](/howtos/parallel-tests.html).

## Scripts

Deder builds only `.scala` and `.java` files. The import skips `.sc` scripts with a warning, and you can still run them with
Scala CLI.
