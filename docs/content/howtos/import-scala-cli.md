---
layout: howto.html
title: Import a Scala CLI project
---

# Import a Scala CLI project

Run `deder import` in the project root:

```shell
deder import                    # autodetects project.scala
deder import --from scala-cli   # explicit
```

Deder runs `scala-cli --power export --json` (or `scala`, which is Scala CLI since Scala 3.5), so Scala CLI must be
installed. It writes `PklProject` and `deder.pkl`, with a module named after the project directory and a `<name>-test` module, and
backs up an existing `deder.pkl` to `deder.pkl.bak1`, `.bak2`, ...

## Main and test code in separate directories

Deder's `sources` are whole directories, while Scala CLI tells tests apart by file name (`Foo.test.scala`) or by a
`test` directory. So the imported build expects main code in `src/` and tests in `test/`, a layout Scala CLI also
understands.

If the code isn't laid out like that, `deder import` lists the files it would move, and stops:

```
Deder needs main and test code in separate directories, so these files would move:
  Main.scala -> src/Main.scala
  Main.test.scala -> test/Main.test.scala
Re-run with --move-files to move them (with `git mv` when they are tracked by git).
```

`deder import --move-files` moves them, keeping their paths below `src/` and `test/`. Tests in the Maven layout get shorter
paths: `src/test/scala/a/FooTest.scala` moves to `test/a/FooTest.scala`. A file with only `//> using`
directives, like `project.scala`, stays where it is: Deder doesn't need it, and the paths in its directives are
relative to its directory. If a moved file has directives with relative paths, check them.

## What is mapped

| Scala CLI                                     | `deder.pkl`                                              |
|-----------------------------------------------|----------------------------------------------------------|
| `scala`                                       | `scalaVersion`                                           |
| `platform` `scala-js` / `scala-native`        | `ScalaJsModule` / `ScalaNativeModule` with their version |
| `dep`, `test.dep`, `compileOnly.dep`          | `deps`, the test module's `deps`, `compileOnlyDeps`      |
| `options`, `test.options`                     | `scalacOptions`                                          |
| `plugin`                                      | `scalacPluginDeps`                                       |
| `javacOpt`                                    | `javacOptions`                                           |
| `javaOpt`, `javaProp`                         | `jvmOptions`, as `-D` for `javaProp`                     |
| `jar`                                         | `jars`, if the file is in the project                    |
| `jsModuleKind`                                | `moduleKind`                                             |
| `resourceDir`, `test.resourceDir`             | `resources`                                              |
| `mainClass`                                   | `mainClass`                                              |
| `repository` (other than Maven Central)       | `repositories`                                           |

`exclude`, `classifier` and other parameters of dependencies are kept. `javaOpt`, `javaProp`, `javacOpt` and `jar` with `test.`,
or in a test file, are only for the test module.

The import warns about directives that it leaves out, so you can add them to `deder.pkl` by hand: `jvm` (`javaHome`),
`buildInfo`, `publish.*` (`publish` and `pomSettings`), other Scala.js and Scala Native linker settings... Scripts (`.sc`) and Markdown sources are skipped.

If something behaves differently than in Scala CLI, see [Coming from Scala CLI](/howtos/coming-from-scala-cli.html).
