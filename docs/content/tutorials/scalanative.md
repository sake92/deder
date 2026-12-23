---
layout: tutorial.html
title: Scala Native Tutorial
description: Deder Scala Native Tutorial
---

# Scala Native Tutorial

> To start from a working project, run `deder new my-app -t scalanative`: it creates the build, some code and a test.

Create a `deder.pkl` file in your project root:

```pkl
amends "https://sake92.github.io/deder/config/early-access/DederProject.pkl"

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

To build the executable in Alpine and ship it in a small container, see
[Build a Scala Native app in Alpine](/howtos/alpine-containers.html).

