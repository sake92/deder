---
layout: philosophy.html
title: Why Pkl?
---

# Why Pkl?

A Deder build is written in [Pkl](https://pkl-lang.org/), and only in Pkl.  
There is no second syntax for simple builds, and no escape hatch into code for complex ones.

Pkl is a middle ground between a data format and a programming language:
it has types, functions and loops, but the result is always plain data.


## Data formats are not enough

Builds can become very complex.
It is not uncommon to have many combinations on multiple axes:
- Scala version
- platform: JVM/JS/Native
- OS: Linux/macOS/Windows

XML, YAML and JSON can't express "the same, but for each of these versions".
So a tool that uses them eventually invents its own syntax for inheritance, conditionals and cross-building,
on top of a format that knows nothing about it.  
For example:
- [Bleep](https://bleep.build/)'s YAML has templates with their own merging rules, `cross` sections,
  and special keys like `for3Use213`
- [Mill's YAML](https://mill-build.org/mill/comparisons/maven.html) has `extends`, which refers to Scala traits,
  and an `!append` tag, because a list otherwise replaces the inherited one

This pattern is well described in [The Configuration Complexity Clock](https://mikehadlow.blogspot.com/2012/05/configuration-complexity-clock.html).


## Programming languages are too much

With a general-purpose language you can do anything in a build, and so can everybody else.
To know what a module's settings are, you have to run the code, sometimes in your head.

In sbt, you write Scala code that makes settings, which make a task graph, which then does the work.
Li Haoyi, the author of Mill, explains why this is hard to follow in
[So, what's wrong with SBT?](https://www.lihaoyi.com/post/SowhatswrongwithSBT.html)
It is from 2017 and some details have changed, but sbt still has these layers.


## Simple, not easy

Deder wants builds to be *simple*, which is not the same as *easy*
(see [Simple Made Easy](https://www.infoq.com/presentations/Simple-Made-Easy/) by Rich Hickey).  
Easy is when you can do anything, right there in the build file.
Simple is when there are few things to know, and they don't get mixed up with each other.

So Deder exposes as little as possible to you:
- `deder.pkl` only describes modules and their settings. It can't define tasks or run your code.
- the schema is all there is: if a setting is not in it, it doesn't exist
- custom logic goes in a [plugin](/howtos/write-plugin.html), written in Scala, with its own typed config

In return, you can open any Deder build and know what you are looking at.


## Plugins can't break the core

Sometimes you really need custom logic. Then you have to write a plugin, and that is more work, on purpose.
You have to stop and think about what goes in, what comes out, and what can be configured.
That usually leads to a better solution than a few quick lines in the build file:
it is typed, it can be tested, and other projects can use it.  
(Or let an AI agent write it, a small plugin with a clear API is a good task for one.)

In sbt, Mill and Gradle, a build can also change how the core works, e.g. replace or wrap the `compile` task.
That is powerful, but then `compile` can mean something different in every project,
and when it breaks, it's hard to tell if it's the build tool or the build.

A Deder plugin can add tasks, and generate sources and resources for the build.
It can use the results of built-in tasks, but it can't replace them: a plugin with a task named `compile` is rejected.
Compiling, caching and running tests should be boring, and work the same everywhere.


## Two languages are not better

Many build tools ended up with more than one way to write the same build:

- **Mill** has [YAML for simple builds and Scala for custom logic](https://mill-build.org/mill/javalib/intro.html)
- **Gradle** has a Groovy and a Kotlin DSL
- **Maven** has XML, and extensions for other formats:
  [Polyglot](https://github.com/takari/polyglot-maven) (YAML, Kotlin, Ruby..) and
  [Mason](https://github.com/maveniverse/mason) (YAML, JSON, HOCON)

Every example, answer and plugin's docs then has to pick one, or show them all.
And if the simple language is not enough anymore, you have to rewrite that part of the build in the other one.

In Deder, a one-module build and a big cross-built one use the same language. You only use more of it.


## What it looks like

This cross-builds a library for 2 Scala versions and 3 platforms, with tests:

```pkl
amends "@deder/DederProject.pkl"

local const strict = new Mixin<ScalaModule> {
  scalacOptions { "-deprecation"; "-Werror" }
}

local const withMunit = new Mixin<ScalaModule> {
  deps { "org.scalameta::munit::1.2.1" }
}

modules {
  for (sv in List("2.13.18", "3.7.4")) {
    ...new CreateCrossModules {
      root = "common"
      template = new ScalaModule { scalaVersion = sv } |> strict
      testTemplate = template.asTest() |> withMunit
      jsTemplate = (template.asJs()) { scalaJsVersion = "1.22.0" }
      jsTestTemplate = jsTemplate.asTest() |> withMunit
      nativeTemplate = (template.asNative()) { scalaNativeVersion = "0.5.10" }
      nativeTestTemplate = nativeTemplate.asTest() |> withMunit
    }.get.all
  }
}
```

Nothing here is specific to Deder's syntax, these are all Pkl features:
- **amending**: `(template.asJs()) { ... }` is a copy of a module with some changes, so shared settings are written once
- **mixins**: `strict` and `withMunit` are reusable pieces of config, applied with `|>` to the modules that need them
- **loops, conditionals and functions**, when you need them

Mistakes are found before anything is built. If you misspell `scalaVersion`:

```
Cannot find property `scalaVersoin` in object of type `ba.sake.deder.config.DederProject#ScalaModule`.

Did you mean any of the following?
scalaVersion
```


## Tooling included

Deder didn't have to invent any of this, it comes with Pkl:
- **IDE support**: official plugins for [IntelliJ](https://pkl-lang.org/intellij/current/index.html),
  [VS Code](https://pkl-lang.org/vscode/current/index.html) and [Neovim](https://pkl-lang.org/neovim/current/index.html),
  with completion, navigation and docs. They work for Deder's settings and for plugins' settings.
- **speed**: Deder's own `deder.pkl`, with 18 modules, is evaluated in about 0.03 seconds (with the native Pkl CLI, on a Mac)
- **packages**: Deder's and plugins' schemas are versioned [Pkl packages](/reference/pkl-project.html), with checksums.
  You can share your own config between projects the same way.
- **code generation**: the classes that Deder and its plugins read the config with are generated from the schemas,
  so they can't get out of sync. Your app can do the same, with the
  [Pkl plugin](https://sake92.github.io/deder-plugins/plugins/pkl.html).
- **Pkldoc**: the [config reference](/reference/config.html) is generated from the schemas


## A real example

[Hardwood](https://github.com/sake92/hardwood/pull/1) is a Java project with a Maven build.
As an experiment, it got a Deder build next to it:

| | Maven | Deder |
|---|---|---|
| Build files | 15 `pom.xml` | 1 `deder.pkl` |
| Lines, without comments and blank lines | 3,230 | 439 |

It is not a completely fair comparison: the Deder build leaves out some things, like license checks and formatting,
and needs a small script to prepare some files. The PR lists all the differences.


## What it costs

- Pkl is one more language to learn. For most builds you need only a small part of it.
- Custom logic always needs a plugin, where in sbt or Mill it can be a few lines in the build.
  You don't always have to write one: e.g. [Sourcegen](https://sake92.github.io/deder-plugins/plugins/sourcegen.html)
  generates sources from your Scala scripts.
