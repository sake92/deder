---
layout: howto.html
title: Speed up clean builds with pipelining
---

# Speed up clean builds with pipelining

Normally a module starts compiling when the modules it depends on are done.
With pipelining it starts earlier: as soon as their types are known, before their class files are written.

Pipelining is off by default. Turn it on for all modules in a shared template:

```pkl
local const baseModule: ScalaModule = new {
  scalaVersion = "3.7.4"
  zincOptions {
    pipelining = true
  }
}
```

or in a single module. The module that others wait for needs the setting, not the ones that depend on it.

## When it helps

It helps clean builds of projects with many modules that depend on each other, when there are idle CPU cores.
How much depends on the project. With a warm server, on a machine with 10 cores:

| Project | Without | With | |
|---|---|---|---|
| [lila](https://github.com/lichess-org/lila), 172 modules, Scala 3 | 72 s | 65 s | 10% faster |
| [http4s](https://github.com/http4s/http4s), its 52 JVM modules for Scala 2.13 | 38 s | 37 s | no clear difference |

In http4s most modules depend on `core`, which has macros, so they wait for it (see [Limitations](#limitations)).

Incremental builds recompile the same files with it and without it.

Measure your own project, with a warm server:

```shell
deder clean -t compile && deder exec -t compile
```

## Limitations

- **Scala versions**: it needs Scala 3.5, 2.13 or 2.12.13, or newer. It is ignored in older ones.
- **Java sources**: a module with Java sources waits for the modules it depends on, and those that depend on it wait for it.
  The Java compiler needs class files.
- **Macros**: modules that depend on a module with macros wait for it, because the compiler runs the macros.
  If most of your modules depend on one like that, move its macros to a separate module.
- **Scala 2 and 3**: a Scala 3 module waits for Scala 2 modules, and the other way around.

Only `compile` starts early. Other tasks, like `run`, `test` and `assembly`, always wait for the class files.
