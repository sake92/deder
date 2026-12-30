---
layout: reference.html
title: Build file (deder.pkl)
---

# Build file (deder.pkl)

The [**config reference**](/config-docs/ba.sake.deder.config/current/DederProject/index.html) lists everything you can set in `deder.pkl`, with types and descriptions.
It is generated from the schema of the latest Deder release.

The most used parts:

| Type | For |
|---|---|
| [Project](/config-docs/ba.sake.deder.config/current/DederProject/index.html) | top-level settings: `modules`, `plugins`, `repositories`, `watchIgnore`, ... |
| [JavaModule](/config-docs/ba.sake.deder.config/current/DederProject/JavaModule.html), [ScalaModule](/config-docs/ba.sake.deder.config/current/DederProject/ScalaModule.html) | dependencies, compiler options, publishing, ... |
| [ScalaJsModule](/config-docs/ba.sake.deder.config/current/DederProject/ScalaJsModule.html) | Scala.js, and its [linker settings](/config-docs/ba.sake.deder.config/current/DederProject/ScalaJsLinkerConfig.html) |
| [ScalaNativeModule](/config-docs/ba.sake.deder.config/current/DederProject/ScalaNativeModule.html) | Scala Native: `mode`, `gc`, `lto`, ... |
| [JavaTestModule](/config-docs/ba.sake.deder.config/current/DederProject/JavaTestModule.html), [ScalaTestModule](/config-docs/ba.sake.deder.config/current/DederProject/ScalaTestModule.html) | test frameworks, parallelism, reports |
| [CreateJavaModules](/config-docs/ba.sake.deder.config/current/DederProject/CreateJavaModules.html), [CreateScalaModules](/config-docs/ba.sake.deder.config/current/DederProject/CreateScalaModules.html), [CreateCrossModules](/config-docs/ba.sake.deder.config/current/DederProject/CreateCrossModules.html) | helpers that create main and test modules together |

A module type also has the settings of the types it extends: click *show inherited* to see them.

To see all the values of your build, also the defaults, install the [Pkl CLI](https://pkl-lang.org/main/current/pkl-cli/index.html) and run `pkl eval deder.pkl`.
