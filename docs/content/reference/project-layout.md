---
layout: reference.html
title: Project layout
---

# Project layout

Deder supports several standard directory layouts for organizing source files.
The layout is controlled by the `layout` parameter on `CreateScalaModules`, `CreateJavaModules`, or `CreateCrossModules`.

## Quick reference

| Layout             | Main Scala source        | Test Scala source        | Resources              | Test module root |
|--------------------|--------------------------|--------------------------|------------------------|------------------|
| `default`          | `{root}/src`             | `{root}/test/src`        | `{root}/resources`      | `{root}/test`    |
| `maven`            | `{root}/src/main/scala`  | `{root}/src/test/scala`  | `{root}/src/main/resources` | `{root}`    |
| `sbt`              | `{root}/src/main/scala`  | `{root}/src/test/scala`  | `{root}/src/main/resources` | `{root}`    |
| `sbt-cross-full`   | shared + `jvm/.../scala` | shared + `jvm/test/...`  | `{root}/shared/src/main/resources` | `{root}` |
| `sbt-cross-pure`   | shared + `.jvm/.../scala`| shared + `.jvm/test/...` | `{root}/src/main/resources`         | `{root}` |
| `sbt-cross-dummy`  | `jvm/src/main/scala`     | `jvm/src/test/scala`     | `{root}/src/main/resources`         | `{root}` |

For Java modules, replace `scala` with `java` and note that `maven`/`sbt` layouts do **not** add `src/main/scala` as an extra source.

Java sources for [multi-release JARs](/howtos/multi-release-jars.html) are in `src-java<version>` in the `default` layout, and in
`src/main/java<version>` in the others, e.g. `src/main/java22`. Only the versions listed in `multiReleaseSources` are compiled.

## Flat-style (`default`)

The default layout uses a flat directory structure — main sources go directly under `src/` at the module root, and the test module lives in a `test/` subdirectory.

```
my-module/
├── src/
│   └── mymodule/Main.scala
├── resources/
│   └── application.conf
└── test/
    ├── src/
    │   └── mymodule/MainTest.scala
    └── resources/
        └── application.conf
```

```pkl
local const myModules = new CreateScalaModules {
  root = "my-module"
  layout = "default"  // this is the default, can be omitted
  template = new { ... }
}
```

Key conventions:

- Main sources: `{root}/src/`
- Main resources: `{root}/resources/`
- Test module root: `{root}/test/` (suffix `/test` is appended automatically)
- Test sources: `{root}/test/src/`
- Test resources: `{root}/test/resources/`

## Maven / SBT style (`maven`, `sbt`)

Both layouts follow the `src/main/...` and `src/test/...` convention used by Maven, Gradle, and SBT.
The directory structure is identical; the difference is how version-specific source directories are named (see [below](#version-specific-source-directories)).

```
my-module/
├── src/
│   ├── main/
│   │   ├── scala/
│   │   │   └── mymodule/Main.scala
│   │   ├── java/                         ← only for Scala modules
│   │   │   └── mymodule/Helper.java
│   │   └── resources/
│   │       └── application.conf
│   └── test/
│       ├── scala/
│       │   └── mymodule/MainTest.scala
│       ├── java/                         ← only for Scala modules
│       │   └── mymodule/HelperTest.java
│       └── resources/
│           └── application.conf
```

```pkl
// Scala module — also picks up src/main/java as an extra source
local const myModules = new CreateScalaModules {
  root = "my-module"
  layout = "maven"  // or "sbt" for SBT-style version dirs
  template = new { ... }
}
```

Key differences from `default`:

- Main and test modules share the same root (no `/test` suffix on the test module)
- For Scala modules, `src/main/java` is automatically added as an extra source directory (Java modules only get `src/main/java`)
- Resources live under `src/main/resources` and `src/test/resources`

### Additional directories

`sources` and `resources` in a template are added to the directories of the layout. A directory can also be named `src`,
like the default one:

```pkl
template = new JavaModule {
  sources { "src" }  // compiles my-module/src/main/java and my-module/src
}
```

`template.asTest()` keeps the added directories. If tests have others, replace them:
`sources = new Listing { "test" }`.

A listing made with `new Listing` must not start with `"src"` (`"resources"` for `resources`): layouts other than `default`
take that for the default value, and leave it out.

## Version-specific source directories

Scala modules can use version-specific source directories to share code across Scala versions.
Deder has two naming styles, controlled by the layout's `versionStyle`.

> **Note:** Version-specific directories are only added for Scala-family modules (Scala, Scala.js, Scala Native). Java modules do not get version-specific source dirs.

### Deder style (`versionStyle = "deder"`)

Used by `default` and `maven` layouts. For Scala version `3.7.4`:

```
src-3/           # major version
src-3.7/         # minor version
src-3.7.4/       # patch version
```

Example with `maven` layout:

```
my-module/
└── src/
    └── main/
        ├── scala/
        ├── scala-3/                      ← version-specific (deder style)
        ├── scala-3.7/
        └── scala-3.7.4/
```

### SBT style (`versionStyle = "sbt"`)

Used by all `sbt*` layouts. For Scala version `3.7.4`:

```
src/main/scala-3/
src/main/scala-3.7/
src/main/scala-3.7.4/
src/main/scala-3.7+/      # binary version and higher
```

The SBT style adds extra "binary version" directories:

- `X.Y+` — matches the current binary version and any higher
- `2.13-` — for Scala 2.12 and older, code for the versions before `2.13`

Scala 3 modules don't have `scala-2.13+`. To share it with Scala 2.13, add it to `sources` in the template:

```pkl
sources { "src/main/scala-2.13+" }
```

## Cross-platform layouts

For projects targeting multiple platforms (JVM, JS, Native), `CreateCrossModules` supports three sbt-style layouts via the `layout` parameter.
With the `default` layout, shared code is in `src/` and platform-specific code in `src-jvm/`, `src-js/` and `src-native/`.

### `sbt-cross-full`

Shared sources go under a `shared/` prefix, platform-specific sources under `jvm/`, `js/`, `native/`:

```
my-module/
├── shared/
│   ├── src/
│   │   ├── main/
│   │   │   ├── scala/                   ← shared across all platforms
│   │   │   ├── scala-3/                 ← version-specific (sbt style)
│   │   │   ├── scala-3.7/
│   │   │   └── resources/               ← shared resources
│   │   └── test/
│   │       └── scala/                   ← shared test sources
├── jvm/
│   └── src/
│       ├── main/
│       │   └── scala/                   ← JVM-specific
│       └── test/
│           └── scala/                   ← JVM-specific test
├── js/
│   └── src/
│       └── main/
│           └── scala/                   ← JS-specific
└── native/
    └── src/
        └── main/
            └── scala/                   ← Native-specific
```

### `sbt-cross-pure`

Like `full`, but shared sources stay at the normal location (no `shared/` prefix).
Platform sources go under dot-prefixed hidden directories:

```
my-module/
├── src/
│   ├── main/
│   │   ├── scala/                       ← shared (no prefix)
│   │   ├── scala-3/                     ← version-specific (sbt style)
│   │   └── resources/
│   └── test/
│       └── scala/                       ← shared test sources
├── .jvm/
│   └── src/
│       └── main/
│           └── scala/                   ← JVM-specific
├── .js/
│   └── src/
│       └── main/
│           └── scala/                   ← JS-specific
└── .native/
    └── src/
        └── main/
            └── scala/                   ← Native-specific
```

### `sbt-cross-dummy`

No shared sources at all. Each platform carries its own complete source tree:

```
my-module/
├── jvm/
│   └── src/
│       ├── main/
│       │   └── scala/                   ← JVM only
│       └── test/
│           └── scala/
├── js/
│   └── src/
│       └── main/
│           └── scala/                   ← JS only
└── native/
    └── src/
        └── main/
            └── scala/                   ← Native only
```

## Configuration

Set the `layout` parameter on the creation helper class:

```pkl
// Flat-style (default)
new CreateScalaModules {
  root = "myapp"
  layout = "default"
  template = new { ... }
}

// Maven-style
new CreateScalaModules {
  root = "myapp"
  layout = "maven"
  template = new { ... }
}

// SBT-style with version-specific dirs
new CreateScalaModules {
  root = "myapp"
  layout = "sbt"
  template = new { ... }
}

// Cross-platform with full shared layout
new CreateCrossModules {
  root = "myapp"
  layout = "sbt-cross-full"
  template = new { ... }
}
```

The `layout` parameter is optional and defaults to `"default"`.

For fine-grained control, you can also define modules manually (without the creation helpers) and specify `sources` and `resources` explicitly:

```pkl
modules {
  new JavaModule {
    id = "mylib"
    root = "mylib"
    sources { "src/main/java"; "src/main/generated" }
    resources { "src/main/resources" }
    type = "java"
  }
}
```
