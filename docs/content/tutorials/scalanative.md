---
layout: tutorial.html
title: Scala Native Tutorial
description: Deder Scala Native Tutorial
---

# Scala Native Tutorial

> To start from a working project, run `deder new my-app -t scalanative`: it creates the build, some code and a test.

Create a `deder.pkl` file in your project root:

```pkl
amends "@deder/DederProject.pkl"

local const cli: ScalaNativeModule = new {
  id = "cli"
  scalaVersion = "3.7.4"
  scalaNativeVersion = "0.5.10"
}

modules {
  cli
}
```

Link it to native:
```shell
deder exec -t nativeLink
```

and run it:
```shell
./.deder/out/cli/nativeLink/cli
```

## Scala Native versions

Set `scalaNativeVersion` to the version your project needs, any Scala Native `0.5.x` is supported.
Deder always links with the module's exact version, because the linker must match the module's `nativelib`.
A few settings (`nativeCOptions`, `nativeCppOptions`) need Scala Native 0.5.9 or newer, Deder reports a clear error if you use them with an older version.

## Threads

If your program uses threads, the linker turns on multithreading, the same as in sbt.
Set `multithreading = true` or `false` in the module to decide yourself. With `false`, code that uses threads doesn't link.

## Alpine

To build in Alpine, install `clang` and `gcc` (`apk add clang gcc`), see the [example Dockerfile](https://github.com/sake92/deder/blob/main/examples/scalanative/Dockerfile).
It uses the JAR client, so that it also works on ARM; on x86_64 you can use the native client.

