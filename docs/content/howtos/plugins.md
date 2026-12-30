---
layout: howto.html
title: Plugins
---

# Plugins

> **Plugin support is still evolving.** The plugin API is designed for binary compatibility (see [Compatibility](#compatibility)), but the configuration schema may still change between releases.
> Watch release notes for breaking changes.

Plugins let you add custom tasks to Deder modules.

Each plugin is a JVM library that the server loads at startup via the Java ServiceLoader mechanism.  
And it reloads them as soon as you change `deder.pkl` build, no need for restarting the server manually!

Check out some official plugins in [deder-plugins repo](https://github.com/sake92/deder-plugins).

To write your own plugin, run `deder new my-plugin -t plugin`. It creates a plugin project with one task, its Pkl schema and
ServiceLoader entry, and a README showing how to add the plugin to another project and run its task.

## Core moving parts

| Component | Role |
|-----------|------|
| `deder-plugin-api` | The API your plugin depends on: the `ba.sake.deder.plugin` package (`DederPlugin`, `PluginContext`, `TaskBuilder`, `TaskContext`, `CoreTasks`, ...). It depends only on `deder-config`, tupson, os-lib and commons-codec. |
| `DederPlugins.pkl` | The base Pkl schema for plugin configs, in the Deder config [Pkl package](/reference/pkl-project.html) (`@deder/DederPlugins.pkl`). Your plugin's schema extends `DederPlugin` and is published as a Pkl package too. |
| Generated config bindings | Java classes generated from your plugin's Pkl schema via `pkl-codegen-java`. The [Pkl plugin](https://sake92.github.io/deder-plugins/plugins/pkl.html) generates them at build time. |

## Trying unreleased plugin API (snapshots)

Every green build on Deder's `main` publishes `deder-plugin-api` (with `deder-config`) as a
`-SNAPSHOT` to Sonatype Central Snapshots, together with the [early-access release](https://github.com/sake92/deder/releases/tag/early-access).
To build a plugin against it, add the snapshots repository to your plugin's `deder.pkl`:

```pkl
repositories {
  new MavenRepository { url = "https://central.sonatype.com/repository/maven-snapshots/" }
}
```

and depend on the snapshot version, e.g. `"ba.sake::deder-plugin-api:0.28.1-SNAPSHOT"`.
For the next patch version after the latest release, check the
[snapshots repository](https://central.sonatype.com/repository/maven-snapshots/ba/sake/deder-plugin-api_3/maven-metadata.xml).
Run the consumer project on the early-access server, so it matches the API your plugin was built against.

## Implementing `DederPlugin`

```scala
import ba.sake.deder.plugin.*

class MyPluginImpl extends DederPlugin:
  def id: String = "my-plugin"

  // Called on every (re)load. Return what the plugin adds to the build, or Left(error) if it can't be used.
  override def init(ctx: PluginContext): Either[String, PluginSetup] =
    val myTask = TaskBuilder[String]("myTask") // the result type needs a JsonRW
      .withDescription("Does something")
      .build { taskCtx =>
        taskCtx.log.info(s"Running for ${taskCtx.module.id}")
        "done"
      }
    Right(PluginSetup(Seq(myTask)))
```

Register the implementation via `META-INF/services/ba.sake.deder.plugin.DederPlugin` (standard ServiceLoader).

`PluginSetup` holds everything the plugin contributes; today that is its tasks (`PluginSetup.empty` for none).
To ship a standalone CLI or app with your plugin, users declare it under `tools` in `deder.pkl` and run it with `deder tool <name>`: tools are separate processes and need no plugin API.

If your plugin owns resources (thread pools, connections, etc.), override `close()` to release them when the plugin is being reloaded/unloaded and when server shuts down.

If a configured plugin can't be loaded (its dependencies don't resolve, `init` returns `Left`, a task name clashes...), `deder exec` fails with the plugin's error and runs nothing, whichever task or module you select.
The next `deder exec` tries to load it again. Commands like `deder plugins`, `modules`, `tasks`, `clean` and `doctor` still work, and so does the IDE, which shows the error.
A running `--watch` shows the error and continues when the plugin loads again.

`PluginContext` gives you the plugin config, the built-in tasks you can depend on, the full `DederProject` and the project root.
In a task, `TaskContext` gives you the module, the results of the task's dependencies, its output directory (`out`), a logger, and helpers to fetch dependencies or run a process in the client.

## Building tasks

Every option of `TaskBuilder` is a `withX` method, and you finish with `build` or `buildCached`:

| Method | Meaning |
|--------|---------|
| `dependsOn(task)` | Run after `task` (for the same module) and receive its result in `taskCtx.depResults`, in `dependsOn` order. |
| `withDescription`, `withCategory` | Shown in `deder tasks`. |
| `withSupportedModuleTypes(Set(...))` | Module types the task exists for; empty (default) means all. |
| `withEnabled(module => ...)` | Decide per module whether the task exists for it. |
| `withSingleton(true)` | Run for one module per invocation, e.g. a task that starts a server. |
| `withTransitive(true)` | Also run the task, first, for the module's `moduleDeps`, and receive their results in `taskCtx.transitiveResults` (grouped by depth, nearest first). This is how a task uses results from other modules. A module dependency without the task is skipped, with its own dependencies. |
| `withCacheVersion(n)` | Bump when a new plugin version makes old cached results unusable (cached tasks only). |
| `build(taskCtx => ...)` | A task that runs on every invocation. |
| `buildCached(taskCtx => ...)` | A task that runs again only when dependency results or args change, otherwise its stored result is reused. Needs at least one `dependsOn`: without one it does not compile. |

Besides regular tasks, `TaskBuilder` has four special kinds:

- `TaskBuilder.sourceFiles(name)` lists files the plugin reads (e.g. `.proto` files). It runs on every build and, in watch mode, on every change. It returns a `SourceFilesTaskBuilder`, which has no `dependsOn`: such a task cannot wait for other tasks.
- `TaskBuilder.configValue[T](name)` returns a value from the plugin's config. Deder does not track the config a task reads directly, so make a cached task depend on such a task: it then runs again when the value changes, also in watch mode when `deder.pkl` changes. The value is printed and stored on disk, so return a hash if it can hold secrets. It returns a `ConfigValueTaskBuilder`, which has no `dependsOn`.
- `TaskBuilder.sourceGenerator(name)` returns a directory of generated sources; the module compiles them.
- `TaskBuilder.resourceGenerator(name)` returns a directory of generated resources; they are added to the module's resources.

Task results are cached as JSON and hashed to detect changes. By default the JSON is hashed, which for a path is only its name.
If your result holds paths, give it a `Hashable` that hashes their contents, e.g. `given Hashable[Report] = Hashable.by(r => (r.files, r.summary))`.
For paths in JSON, import `ba.sake.deder.plugin.given`.

## Depending on built-in tasks from a plugin

Use `ctx.coreTasks`, `ctx.scalaJsTasks` and `ctx.scalaNativeTasks`:

```scala
import ba.sake.deder.plugin.*
import ba.sake.deder.config.DederProject.ModuleType

class MyPluginImpl extends DederPlugin:
  def id: String = "my-plugin"

  override def init(ctx: PluginContext): Either[String, PluginSetup] =
    val afterCompile = TaskBuilder[String]("afterCompile")
      .dependsOn(ctx.coreTasks.compile)
      .build { taskCtx =>
        val Tuple1(compiled) = taskCtx.depResults
        s"compiled into ${compiled.classesDir}, with ${compiled.warnings.size} warnings"
      }

    val afterScalaJsLink = TaskBuilder[String]("afterScalaJsLink")
      .withSupportedModuleTypes(Set(ModuleType.SCALA_JS, ModuleType.SCALA_JS_TEST))
      .dependsOn(ctx.scalaJsTasks.fastLinkJs)
      .build { taskCtx =>
        val Tuple1(linked) = taskCtx.depResults
        s"linked into ${linked.outputDir}"
      }

    Right(PluginSetup(Seq(afterCompile, afterScalaJsLink)))
```

To run a test module's tests yourself, e.g. with instrumented classes on the classpath, depend on
`ctx.coreTasks.testClasses` and `ctx.coreTasks.runClasspath`, then call
`taskCtx.runTests(TestRequest(tests, classpath).withArgs(taskCtx.args))`. It runs the tests in forked JVMs with
the module's test settings, like the `test` task, and returns a `TestResults`. If you run test frameworks yourself,
`tests.frameworks` has their class names, and the suites of each with the fingerprint it was found by.

To compile sources in your task, e.g. instrumented copies of a module's sources, call `taskCtx.compile`. It uses the same
compiler as the `compile` task and returns the errors and warnings with their positions, instead of failing the task:

```scala
val instrumentedClasses = TaskBuilder[os.Path]("instrumentedClasses")
  .dependsOn(ctx.coreTasks.scalaVersion)
  .dependsOn(ctx.coreTasks.sourceFiles)
  .dependsOn(ctx.coreTasks.scalacOptions)
  .dependsOn(ctx.coreTasks.scalacPlugins)
  .dependsOn(ctx.coreTasks.compileClasspath)
  .dependsOn(ctx.coreTasks.compile) // also compiles the modules this one depends on
  .build { taskCtx =>
    val (scalaVersion, sources, options, plugins, classpath, original) = taskCtx.depResults
    val request = CompileRequest(
      scalaVersion,
      sources = instrument(sources, taskCtx.out / "sources"), // your code: writes changed copies
      classpath = classpath.filterNot(_ == original.classesDir),
      classesDir = taskCtx.out / "classes" // must be inside taskCtx.out, emptied on every call
    ).withScalacOptions(options).withScalacPlugins(plugins)
    val result = taskCtx.compile(request)
    result.errors.foreach(e => taskCtx.log.error(e.toString))
    if !result.success then throw RuntimeException("The instrumented sources don't compile")
    result.classesDir
  }
```

Every call compiles all the sources. Only the options in the request are used. `compileClasspath` only lists the
classpath, including the module's own classes: depend on `compile` too, so that everything on it is compiled.

When you depend on `scalaJsTasks` or `scalaNativeTasks`, limit the task to matching module types, otherwise the dependency does not exist for plain JVM modules.

The built-in tasks are a deliberately small, curated set, with results in plain types (`os.Path`, `String`, ...) and API classes (`CompileResult`, `JsLinkOutput`, `NativeLinkOutput`, `Dependency`, ...). Deder's internal tasks are not part of the plugin API. If you need a built-in task that is not exposed, open an issue.

## Compatibility

`deder-plugin-api` is designed so that a plugin compiled against one version keeps working with newer Deder servers:

- data types are final classes without public constructors or `copy`, and builders use `withX` methods, so fields and options can be added
- traits that Deder implements (`PluginContext`, `TaskContext`, `CoreTasks`, `Logger`, ...) may get new methods: do not implement them in plugins, except as test doubles
- `DederPlugin`, which plugins implement, only gets new methods with a default implementation
- everything under `ba.sake.deder.plugin.internal` is internal and may change in any release

A plugin runs in its own classloader. It shares only these with the server: `deder-plugin-api`, `deder-config`, the Scala standard library, tupson (with jsoniter-scala core, which its derived codecs use), os-lib (with geny) and Pkl. Those always come at the server's versions. Every other dependency of the plugin comes from the plugin's own JARs, at the version the plugin asked for, even when the server bundles another version of it (e.g. scala-xml or scala-parser-combinators), and the server's other libraries and internals are not visible to it. When `deder.pkl` changes, plugins are loaded again; the previous ones are closed once the requests that started before the change have finished.

Because the Scala standard library is shared, build your plugin with a Scala version no newer than the server's (currently the 3.9 LTS line). Scala 3 is only backward compatible: a plugin compiled with a newer Scala can call library methods the server's older Scala library does not have, which fails with `NoSuchMethodError` when the plugin runs.

## Typed plugin config

### 1. Define the Pkl schema, as a Pkl package

The schema lives in its own directory (e.g. `pkl/`), with a `PklProject` that publishes it as a
[Pkl package](/reference/pkl-project.html) built on the Deder config package:

```pkl
// pkl/PklProject
amends "pkl:Project"

package {
  name = "my-plugin"
  baseUri = "package://pkg.pkl-lang.org/github.com/example/my-deder-plugin/\(name)"
  version = "1.0.0"
  packageZipUrl = "https://github.com/example/my-deder-plugin/releases/download/\(name)@\(version)/\(name)@\(version).zip"
}

dependencies {
  // the oldest Deder version the plugin supports: projects on a newer one use theirs
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.28.0" }
}
```

```pkl
// pkl/MyPluginModule.pkl
module com.example.MyPluginModule

import "@deder/DederPlugins.pkl" as P

class MyPlugin extends P.DederPlugin {
  id = "my-plugin"
  deps { "com.example::my-deder-plugin:1.0.0" }
  config: MyPluginConfig = new {}
}

class MyPluginConfig {
  greeting: String = "Hello"
}

// used for parsing on the plugin side
config: MyPluginConfig = new {}
```

`pkl project package pkl` builds the package. The simplest place to publish it is a GitHub release, like Deder and Pkl's own
packages: upload the built files to a release tagged `<name>@<version>` (e.g. `my-plugin@1.0.0`).
`pkg.pkl-lang.org/github.com/<owner>/<repo>/<name>@<version>` redirects to it, but only for `X.Y.Z` versions, not
pre-releases like `1.0.0-rc.1`. Any HTTPS host works too: the metadata must be at
`https://<baseUri without package://>@<version>` and the zip at `packageZipUrl`. Deder itself serves the metadata from
GitHub Pages and the zip from a GitHub release.
A published version must never change, because projects pin its checksum.
The plugin JAR doesn't need the schema: Deder evaluates the user's `deder.pkl` and maps your plugin's config onto the
generated classes.

### 2. Generate Java bindings

Let the [Pkl plugin](https://sake92.github.io/deder-plugins/plugins/pkl.html) generate the Java config classes at build time,
at your plugin project's root. Add it to the root `PklProject`:

```pkl
dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.28.0" }
  ["pkl"] { uri = "package://sake92.github.io/deder-plugins/pkl/pkl@0.9.0" }
}
```

and to `deder.pkl`:

```pkl
import "@pkl/PklPlugin.pkl" as PklP

plugins {
  new PklP.PklPlugin {
    config {
      defaults {
        enabled = true
        javaCodegen {
          sourceModules { "pkl/MyPluginModule.pkl" }
        }
      }
    }
  }
}
```

The classes are regenerated whenever the schema changes, so there is nothing to regenerate by hand or commit.
Commit `pkl/PklProject.deps.json` (create it with `pkl project resolve pkl`): the generator needs it to resolve `@deder/DederPlugins.pkl`.
See the [deder-plugins repo](https://github.com/sake92/deder-plugins) for complete plugins.

### 3. Read config in `init` function

```scala
import ba.sake.deder.plugin.*

class MyPluginImpl extends DederPlugin:
  def id: String = "my-plugin"

  override def init(ctx: PluginContext): Either[String, PluginSetup] =
    val pluginModule = ctx.evaluateConfig(classOf[MyPluginModule])
    val greeting = pluginModule.config.greeting

    val myTask = TaskBuilder[String]("myTask")
      .build { taskCtx =>
        taskCtx.log.info(greeting)
        greeting
      }
    Right(PluginSetup(Seq(myTask)))
```

In tests, `PluginConfigEvaluator.evaluate(os.pwd / "pkl/MyPluginModule.pkl", "config { greeting = \"Hi\" }", classOf[MyPluginModule])` evaluates config text the same way, without a server, inside the schema's Pkl project.

### 4. Use typed config in a `deder.pkl` (consumer project)

Add your plugin's package to the project's `PklProject`:

```pkl
dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.28.0" }
  ["my-plugin"] { uri = "package://pkg.pkl-lang.org/github.com/example/my-deder-plugin/my-plugin@1.0.0" }
}
```

then import it by name and instantiate the typed plugin class directly:

```pkl
amends "@deder/DederProject.pkl"

import "@my-plugin/MyPluginModule.pkl" as MPM

plugins {
  new MPM.MyPlugin {
    config = new {
      greeting = "Hello from typed config!"
    }
  }
}
```

## Local development workflow

1. **Build your plugin** and publish it to your local Maven repository (`deder exec -t publishLocal`).
   With the [Pkl plugin](#2-generate-java-bindings), schema changes are picked up by the build.
2. **Point your test project** at the local version via `deps` in `MyPluginModule.pkl`, and at the local schema with a
   local dependency in its `PklProject`: `["my-plugin"] = import("../my-deder-plugin/pkl/PklProject")`.
