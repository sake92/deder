---
layout: howto.html
title: Import an sbt project
---

# Import an sbt project

Run `deder import` in the project root, next to `build.sbt`:

```shell
deder import              # autodetects build.sbt
deder import --from sbt   # explicit
```

It works with sbt 1 and 2. Deder runs `sbt`, so it must be installed and able to load the build. It adds a plugin in
`project/exportBuildStructure.sbt` while it runs, and removes it afterwards. If the build doesn't set its sbt version, the import
writes one to `project/build.properties`.

The import writes `deder.pkl` and `PklProject`, and backs up an existing `deder.pkl` to `deder.pkl.bak1`, `.bak2`, ...

Then build and test:

```shell
deder modules
deder exec -t test
```

## What is mapped

| sbt | `deder.pkl` |
|---|---|
| project | a main and a test module, with the `sbt` [layout](/reference/project-layout.html) |
| root project that only aggregates others | left out |
| `crossScalaVersions`, `projectMatrix` | modules for each Scala version |
| `crossProject` (JVM, Scala.js, Scala Native) | modules for each platform, with a cross-platform layout |
| `libraryDependencies` | `deps`; `Provided` and `Optional` ones go to `compileOnlyDeps` and the test module, `Test` ones to the test module. An app that uses an `Optional` one when it runs needs it in `deps`. A `classifier` is kept |
| `unmanagedSourceDirectories` | `sources`, if the layout doesn't have them already. They can be outside of the module, e.g. `"../src/test/scala"` |
| compiler plugins | `scalacPluginDeps` |
| `dependsOn` | `moduleDeps`, also for `optional` and `provided` ones. With `provided->provided`, the `provided` dependencies of the other project are in `compileOnlyDeps` |
| `scalacOptions`, `javacOptions` | the same names, for main and test modules |
| `semanticdbEnabled := true` | `semanticdbEnabled` |
| `usePipelining`, `exportPipelining` | [`zincOptions.pipelining`](/howtos/pipelining.html) |
| `compileOrder` | `compileOrder`, in modules with both Java and Scala sources |
| `IntegrationTest`, `config("benchmark")` and other configurations with their own sources | a module for each, e.g. `app-it`. A test module, if the build adds the settings of tests to the configuration |
| `Compile / mainClass` | `mainClass` |
| `run / javaOptions`, if `run` is forked: `run / fork := true` | `jvmOptions` of the main module |
| `Test / javaOptions`, if the tests are forked | `jvmOptions` of the test module |
| `run / envVars` and `Test / envVars`, if they are forked | `forkEnv` of the main and test module |
| `dependencyOverrides` | `forcedVersions`. They also apply to modules that depend on this one |
| tests that aren't forked, which is the default | `testWorkingDir = "project"`, because sbt runs them in the root of the build |
| `Test / baseDirectory` set to the root of the build, for forked tests | `testWorkingDir = "project"` |
| `Test / skip := true` | the test module is left out, unless other modules depend on it |
| `scalaJSLinkerConfig` | `moduleKind` |
| `nativeConfig` | `multithreading`, `gc`, `mode`, `lto` |
| sbt-tpolecat, sbt-typelevel | the [module templates](/howtos/scalac-options.html) with their options |
| `resolvers` | `repositories` |
| `organization`, `version`, `versionScheme`, `licenses`, `developers`, `scmInfo`, ... | `publish = true` and `pomSettings`. Without a license only `pomSettings`, with `publish / skip := true` nothing |
| `Automatic-Module-Name` in `packageOptions` | `manifest` |

If something behaves differently than in sbt, see [Coming from sbt](/howtos/coming-from-sbt.html).

## What to do yourself

- **`envVars` with values of this machine**, paths or from `sys.env`: they can be secrets, so the import leaves them out with a
  warning. Set them in `forkEnv`.
- **Arguments of test frameworks** (`Tests.Argument`): pass them [on the command line](/reference/testing.html#framework-arguments).
  The import warns about them, and prints the command.
- **Integration tests**: unlike `sbt test`, `deder exec -t test` also runs those of `IntegrationTest`. To leave them out, exclude their modules, e.g. `-m ~app-it`.
- **Tests of sbt-multi-jvm** (`src/multi-jvm`) can't be imported, Deder doesn't run tests in more JVMs that talk to each other. The import warns about them.
- **Other Scala.js and Scala Native options**, e.g. `withESFeatures` or `withLinkingOptions`: set them in the module's template.
  The import warns about those of `nativeConfig`.
- **Generated sources and resources** are copied to `src_generated` and `resources_generated` directories, and won't change
  when their generator does. To generate sources in Deder, use the [Sourcegen plugin](https://sake92.github.io/deder-plugins/plugins/sourcegen.html).
- **sbt plugins and custom tasks**: look for a [Deder plugin](/howtos/plugins.html).
- **Projects that are sbt plugins** (`sbtPlugin := true`) are left out, with a warning: only sbt can build them.
- **Filtered sources** (`includeFilter`, `excludeFilter`, `Compile / unmanagedSources := ...`): Deder compiles all files in the source directories, so move or delete
  those that sbt leaves out. The import warns if the build uses these settings.
- **OSGi headers** of sbt-osgi aren't added to the JARs. The import warns about it.
- **Publishing**: check which modules have `publish = true`: sbt can publish every project by default. To take the version from Git tags, like sbt-ci-release,
  remove `version` from `pomSettings`, see [Release to Maven Central](/howtos/ci-release.html).
- **Flaky tests**: Deder runs test classes in parallel by default, see [Running tests in parallel](/howtos/parallel-tests.html).
