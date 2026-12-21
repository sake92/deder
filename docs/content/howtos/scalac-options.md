---
layout: howto.html
title: Recommended scalacOptions
---

# Recommended scalacOptions

Deder ships the compiler options of [sbt-tpolecat](https://github.com/typelevel/sbt-tpolecat) and
[sbt-typelevel](https://github.com/typelevel/sbt-typelevel) for Scala 2.12, 2.13 and 3, in two Pkl modules:
`DederTpolecat.pkl` and `DederTypelevel.pkl`. Both enable many warnings (unused imports, value discard, ...).

Warnings don't fail the build locally. When the `CI` environment variable is set, they do:
`-Werror` (Scala 3, 2.13) or `-Xfatal-warnings` (2.12) is added.

Use the same Deder version in the import as in `amends`.

## Add them to your modules

`scalacOptionsFor` returns the options for a Scala version:

```pkl
amends "https://sake92.github.io/deder/config/early-access/DederProject.pkl"

import "https://sake92.github.io/deder/config/early-access/DederTpolecat.pkl"

local const baseModule: ScalaModule = new {
  scalaVersion = "3.7.4"
  scalacOptions = DederTpolecat.scalacOptionsFor(scalaVersion)
}
```

To add options of your own, spread them into a listing:

```pkl
scalacOptions {
  ...DederTpolecat.scalacOptionsFor(scalaVersion)
  "-Xmax-inlines:64"
}
```

## Start modules from a template

The modules also have module templates with the options already set, for every Scala version and platform,
e.g. `tpolecatScala3`, `tpolecatScala213Test`, `tpolecatScala3Js`, `tpolecatScala3Native`:

```pkl
modules {
  (DederTpolecat.tpolecatScala3) {
    id = "app"
    scalaVersion = "3.7.4"
  }
}
```

Always set `scalaVersion` on a template: its default is only a placeholder.
For cross-built modules, `forVersion(scalaVersion)`, `testForVersion(...)`, `jsForVersion(...)` and the other
`...ForVersion` functions pick the template for a Scala version.
`deder import` uses these templates when it imports an sbt build that uses sbt-tpolecat or sbt-typelevel.

## Notes

- `CI` is read when the server loads `deder.pkl`, so it comes from the environment the server started in.
  After changing it, restart the server with `deder shutdown`.
- Use `DederTypelevel` the same way, it has the same functions and templates (`typelevelScala3`, ...).
