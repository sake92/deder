---
layout: howto.html
title: Dependencies
---

# Dependencies

Dependencies are written using Coursier's Dependency syntax.
See https://github.com/coursier/dependency for more details.

## How to add a Java library dependency?

Similar to Gradle syntax, you use colons to separate `groupId`, `artifactId`, and `version`:
```pkl
deps {
  "org.immutables:value-annotations:2.12.0"
}
```


## How to add a Scala library dependency?

Here you need to use double-colon syntax for first separator:
```pkl
deps {
  "ba.sake::sharaf-undertow:0.17.0"
}
```

If this is a Scala 3 module, then it resolves to `"ba.sake:sharaf-undertow_3:0.17.0"`.
Notice how it adds the Scala binary version suffix `_3`, and goes back to single-colon.

> This can be used if you want to add a Scala 2 library to a Scala 3 project.
> E.g. `"com.example:my_scala2_lib_2.13:0.0.1"`


## How to add a Scala.js library dependency?

For Scala.js modules, use double-colon syntax in BOTH places:
```pkl
deps {
  "org.scala-js::scalajs-dom::2.2.0"
}
```

Besides the Scala binary version suffix `_3`, it will also prepend the *platform suffix*,
it will resolve to `"org.scala-js:scalajs-dom_sjs1_3:2.2.0"`.
Notice the `_sjs1` suffix, which means it is a Scala.js 1 dependency.

## How to add a Scala Native library dependency?

Scala Native also uses double-colon syntax in both places:

```pkl
deps {
  "com.armanbilge::epollcat::0.1.4"
}
```

It resolves with a native platform suffix (for example `_native0.5`).


## How to add a Scalac plugin dependency?


Here you need to use triple-colon syntax as first separator:
```pkl
scalacPluginDeps {
  "org.wartremover:::wartremover:3.5.0"
}
```


If this is a Scala `3.7.2` module, then it resolves to `"org.wartremover:wartremover_3.7.2:3.5.0"`.

Notice how it adds the *full Scala version* suffix `_3.7.2`, not just the binary version.
This is because compiler plugins depend on compiler internals, so they have to use a specific version.

## How to add a dependency only for compilation?

List it in `compileOnlyDeps`, e.g. annotations, or a library that is optional for the users of your module:

```pkl
compileOnlyDeps {
  "com.google.errorprone:error_prone_annotations:2.42.0"
}
```

It isn't on the runtime classpath, or on the one of modules that depend on this one. Test modules that need it list it in `deps`.
In a published POM it has the scope `provided`, so users of your module don't get it transitively.

## How to use a module as a Scalac plugin?

A Scala compiler plugin can be a module of the same project:

```pkl
local const myPlugin: ScalaModule = new {
  id = "my-plugin"
  scalaVersion = "3.7.4"
  compileOnlyDeps { "org.scala-lang::scala3-compiler:3.7.4" } // Scala 2: "org.scala-lang:scala-compiler:2.13.18"
}

local const app: ScalaModule = new {
  id = "app"
  scalaVersion = "3.7.4"
  scalacPluginModuleDeps { myPlugin }
}
```

The plugin needs its descriptor in `my-plugin/resources`: `plugin.properties` for Scala 3, `scalac-plugin.xml` for Scala 2.
Both modules must use the same `scalaVersion`. Dependencies of the plugin are included.
When the plugin changes, Deder recompiles the modules that use it.

For Java see [Annotation processors](/howtos/annotation-processors.html#use-a-module-as-a-processor).

## How to use a BOM?

A BOM ("bill of materials") is a list of library versions that are tested together, published as a Maven artifact.
Spring Boot, Jackson, the AWS SDK, Netty and many others have one.
Add it to `bomDeps`, and leave out the versions of the libraries it lists:

```pkl
bomDeps {
  "org.springframework.boot:spring-boot-dependencies:3.5.0"
}
deps {
  "org.springframework.boot:spring-boot-starter-web"
  "com.fasterxml.jackson.core:jackson-databind"
}
```

To upgrade all of them, change only the version of the BOM.
A BOM adds nothing to the classpath by itself, it only chooses versions:

- **Your dependencies without a version** get the one from the BOM. This works in `deps`, `compileOnlyDeps` and
  `javacAnnotationProcessorDeps`. If no BOM has the library, the build fails and says which one needs a version.
- **A version you declare wins** over the BOM.
- **Transitive dependencies** get the version from the BOM too, even if it's older than the one a library asks for.
  So if you declare a newer `jackson-databind` than the BOM has, its `jackson-core` still comes from the BOM: declare that one too.
- **With several BOMs**, the first one that lists a library wins.

BOMs also apply to the transitive dependencies of modules that depend on this one with `moduleDeps`; a module's own BOMs go first.
Dependencies *declared* without a version need the BOM in their own module, so put `bomDeps` in your shared template if many modules use it.
Test modules made with `asTest()` keep the BOMs of the main module.

In a published POM, dependencies have their real versions, and the BOMs are imported in `dependencyManagement`.
See the chosen versions with `deder exec -t depsTree -m mymodule`.

To publish a BOM for your own modules, see [Publish a BOM](/howtos/publish-bom.html).

## How to force the version of a library?

Use `forcedVersions` when a library that you don't depend on directly has the wrong version,
e.g. to fix a vulnerability before the library that brings it in is updated:

```pkl
deps {
  "com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.2"
}
forcedVersions {
  "org.yaml:snakeyaml:2.4"
}
```

- **A forced version wins** over `deps`, `bomDeps` and the version other libraries ask for, even if it's older.
  Without it, the highest version wins.
- It adds nothing to the classpath by itself: if nothing depends on the library, it has no effect.
- It works for `deps`, `compileOnlyDeps`, `javacAnnotationProcessorDeps` and their transitive dependencies.
- If a library is listed twice, the last one wins, so a module can change a version from its template.

Forced versions also apply to modules that depend on this one with `moduleDeps`, even to versions declared there.
A module's own forced versions go first. Test modules made with `asTest()` keep the ones of the main module.

In a published POM, the forced versions of libraries that the module uses, also transitively, are listed in
`dependencyManagement`. Not every build tool uses that for transitive
dependencies, so users of your library may still get another version. If they need this one, declare it in `deps` too.

## How to add a local JAR?

For a JAR that isn't in any repository (e.g. a vendor SDK), commit it to your repo and list it in `jars`,
relative to the module root:

```pkl
jars {
  "lib/vendor-sdk.jar"
}
```

- The JAR must be inside the project.
- It goes on the compile and runtime classpath of the module and of the modules that depend on it, and into `assembly`.
- Deder hashes the JAR's contents, so replacing it with a new version recompiles the modules that use it, also in watch mode.
- It is not published: the POM of a published module can't refer to a local file.
  Publish the JAR to a repository (see [Custom Repositories](/reference/repositories.html)) if consumers need it.

## What if a dependency needs a library that is a module in my build?

Then only the module is used, like in Maven and sbt. For example, `jimfs` needs a released `guava`, but this build has its own:

```pkl
local const guava = new JavaModule {
  id = "guava"
  pomSettings { groupId = "com.google.guava"; artifactId = "guava" /* ... */ }
}
local const guavaTests = new JavaTestModule {
  id = "guava-tests"
  moduleDeps { guava }
  deps { "com.google.jimfs:jimfs:1.3.1" }
}
```

The released `guava` JAR isn't on the classpath of `guava-tests`, whatever its version.
Deder compares the published name: `groupId` and `artifactId` in `pomSettings`, with the Scala version and platform suffix.
Modules that don't depend on `guava` still get the JAR.

## Advanced declarations

Deder passes dependency strings to Coursier's parser (`DependencyParser.parse`), so you can use advanced declarations like:

```pkl
deps {
  // Exclude transitive dependencies, `%%` for Scala libraries and `%` for Java ones:
  "org.other:lib:2.0,exclude=org.example%%transitive-dep"
  "org.another:lib:3.0,exclude=org.foo%foo-lib,exclude=org.bar%%bar-lib"

  // Keep only the direct dependency (no transitives):
  "com.lihaoyi:os-lib_3:0.11.6,intransitive"
}
```

`,url=` is not supported, Deder reports an error for it. For a JAR that isn't in any repository, use [`jars`](#how-to-add-a-local-jar).

## How to see the dependency tree?

```shell
deder exec -t depsTree -m mymodule
```

It shows all transitive dependencies, with their sizes and version conflicts.

**Output includes:**
- Direct JAR size and aggregated transitive size (e.g., `2.1MB | 3.3MB`)
- Version conflicts flagged inline and in summary
- Total dependency tree size

**Example tree output:**

```
Dependency Tree for module: core
Total size: 245MB
⚠️  Conflicts: 1

Direct Dependencies:
└── org.junit.jupiter:junit-jupiter-api:5.9.2 (2.1MB | 3.3MB)
    ├── org.opentest4j:opentest4j:1.2.1 (95KB | 95KB)
    └── org.junit.platform:junit-platform-commons:1.9.2 (1.2MB | 1.2MB)

⚠️  Version Conflicts:
  org.opentest4j:opentest4j:
    • 1.2.0
    • 1.2.1
    ➜ Resolved: 1.2.1
```

## How to check for dependency updates?

```shell
deder exec -t depsUpdates             # all modules
deder exec -t depsUpdates -m app      # one module
deder exec -t depsUpdates -f json     # machine-readable
```

```
  ✅ app
       scalaVersion         3.7.2   →  patch 3.7.4, minor 3.10.1
       com.lihaoyi::pprint  0.9.5   →  patch 0.9.6
       org.jsoup:jsoup      1.21.1  →  patch 1.21.2, minor 1.24.1
```

It checks the versions you declare: `bomDeps`, `forcedVersions`, `deps`, `compileOnlyDeps`, `javacAnnotationProcessorDeps`, `scalacPluginDeps`
and `scalaVersion`, against your configured repositories. Transitive dependencies are not checked.

For each one it shows the newest **patch** (same major and minor version), **minor** (same major) and **major** update.
If you stay on a Scala LTS line, take the patch update and ignore the minor one.

- Pre-releases (`-RC1`, `-M2`, `-alpha`, ...) are hidden, unless you already use one.
- Dependencies without a version are skipped: update their [BOM](#how-to-use-a-bom).
- Versions that can't be compared are skipped: ranges like `[1.0,2.0)`, `latest.release` and branch names.
- Deder doesn't change `deder.pkl` for you: versions are often shared in a `local const`, so edit them yourself.
- Deder doesn't cache the results, but coursier caches version listings (by default for 24 hours), so a version published minutes ago may not show up yet.

## Using dependencies from `publishLocal`

`deder exec -t publishLocal` publishes to `~/.m2/repository` by default (or to `publishLocalTo` if configured).
It is available only on modules with `publish = true`.
Deder checks the local Maven repo by default, so you can depend on the published artifact immediately.

- See [Publishing Tutorial](/tutorials/publishing.html#publish-to-local-maven-repository)
- See [Custom Repositories](/reference/repositories.html#resolution-order)
