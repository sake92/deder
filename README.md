
# Deder

Config based, concurrent-first, client-server JVM build tool.

Feedback and [contributions](CONTRIBUTING.md) are very welcome! :heart:

## Demos



### Hello world
[![asciicast](https://asciinema.org/a/1258813.svg)](https://asciinema.org/a/1258813)



### Watch mode
[![asciicast](https://asciinema.org/a/1258808.svg)](https://asciinema.org/a/1258808)



## Current status and features
- **CLI client** with shell completions
- **BSP client** with support for VSCode and IntelliJ
- **explore the build** with listing modules, tasks, and execution plans (as JSON, Mermaid or DOT graphs)
- **package** module as JAR, uber JAR, Scala.js bundle, Scala Native executable, GraalVM native executable
- **publish** module locally to ~/.m2 and to Maven Central
- executing **tests**
- **REPL** (scala and jshell)
- **watch mode** with **concurrent execution** in multiple terminals
- **import from sbt, Maven and Scala CLI**
- **web and TUI dashboards**, built in
- **OTEL** tracing support
- **plugins** support with **automatic reloading**


## Can it build serious projects?

Yes, and `deder import` writes the build for you: [Guava](https://github.com/google/guava) (1.4 million tests), [Netty](https://github.com/netty/netty), [lila](https://github.com/lichess-org/lila) (the Lichess server, 172 modules), [Jackson Databind](https://github.com/FasterXML/jackson-databind), [Gson](https://github.com/google/gson), [Dropwizard](https://github.com/dropwizard/dropwizard), [Commons Lang](https://github.com/apache/commons-lang), [jsoup](https://github.com/jhy/jsoup) and [more](examples/real-world).  
Every week [CI](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) imports them from sbt or Maven, compiles them and runs their tests. A few need small edits after the import, and some build plugins have to be added by hand.


## Concepts
- **project** is the root of your git repo
- **module** is a "subproject", like `common`/`frontend`/`app`..
- **task** is something you can run *on a module*, like `compile`/`test`/`run`/`assembly`..

The [examples](examples) folder has working projects that show you how to use Deder to build, cross-build, test, publish, and use Scala.js / Scala Native.



## Installation

Deder has 2 components: server and client.  
Client automatically downloads correct server from [Github releases](https://github.com/sake92/deder/releases) (version is based on the Deder config package in your `PklProject`).

Deder server requires **JDK 21**+ (using virtual threads).

So you only have to install the CLI client.  
We provide **native executables** (built with GraalVM) as a brew package on macOS/Linux and as scoop package on Windows.  
If none of those work for you, you can use plain JAR from the releases (you might want to write a helper script..).

### macOS and Linux (Homebrew)

```shell
brew tap sake92/tap
brew install deder
```

### Windows 10+

```shell
scoop bucket add sake92 https://github.com/sake92/scoop-bucket.git
scoop install deder
```

### Early-access client installation

> [!NOTE]
> Use this only if installations above fail, or you want to test latest snapshot of the client!

1. download `deder-client.jar` (or a native version) from [early-access release](https://github.com/sake92/deder/releases/tag/early-access)
1. rename it to just `deder`
1. do `chmod +x deder`
1. put it in `PATH`


## Common commands

```shell
deder new my-app                    # create a project from a template
deder exec                          # compile all modules (default task)
deder exec -t compile -m common     # compile a specific module
deder exec -t test                  # run all tests
deder exec -t test -m mymod-test    # run tests for one module
deder exec -t assembly -m app       # build an uber JAR
deder exec -t run -m app --watch    # run with file-watching
deder import                        # import project from sbt, Maven or Scala CLI
deder bsp install                   # write BSP config for IDE import
deder tool webui                    # open the web dashboard
deder tool tui                      # open the terminal dashboard
deder doctor                        # diagnose setup problems
deder shutdown                      # stop the background server
```

For the full command reference see the [Cheatsheet](https://sake92.github.io/deder/reference/cheatsheet.html).  
If something doesn't work, start with [`deder doctor`](https://sake92.github.io/deder/reference/doctor.html).  
Using an AI coding agent? See [Use Deder with AI coding agents](https://sake92.github.io/deder/howtos/ai-agents.html).

## IDE setup

- [Metals](https://scalameta.org/metals/) supports Deder import out of the box
- IntelliJ: run `deder bsp install` first and then open as a BSP project
- [Basamake](https://sake92.github.io/basamake/): lightweight, if you don't need all the features of the other two

See [Set up your IDE](https://sake92.github.io/deder/howtos/ide.html).

Supported features:
- import of project
- navigation
- compilation and diagnostics
- run main classes
- run tests


## Dashboards

Deder ships with two dashboards, no installation needed:
- [web dashboard](https://sake92.github.io/deder/howtos/web-dashboard.html): `deder tool webui`
- [TUI dashboard](https://sake92.github.io/deder/howtos/tui-dashboard.html): `deder tool tui`

Both show modules, live requests, history and stats, and can run tasks.


## Plugins

Deder supports custom tasks via a plugin API.
See how to [use plugins](https://sake92.github.io/deder/howtos/plugins.html) and how to [write one](https://sake92.github.io/deder/howtos/write-plugin.html).

Some of the [official plugins](https://sake92.github.io/deder-plugins/):
- [Build Info](https://sake92.github.io/deder-plugins/plugins/build-info.html): generates a `BuildInfo` object
- [Sourcegen](https://sake92.github.io/deder-plugins/plugins/sourcegen.html): generates sources from your Scala scripts
- [Protobuf](https://sake92.github.io/deder-plugins/plugins/protobuf.html): generates protobuf and gRPC code
- [OpenAPI4s](https://sake92.github.io/deder-plugins/plugins/openapi4s.html): generates Scala code from OpenAPI
- [Spring Boot](https://sake92.github.io/deder-plugins/plugins/spring-boot.html): bundles and runs Spring Boot apps

## Adoption
Deder is used in some of my OSS projects:
- https://github.com/sake92/deder (yes, it bootstraps itself!)
- https://github.com/sake92/regenesca
- https://github.com/sake92/squery
- https://github.com/sake92/tupson
- https://github.com/sake92/sharaf


## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for how to build Deder locally, run integration tests, setup tracing etc.


