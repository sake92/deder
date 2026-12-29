---
layout: reference.html
title: Cheatsheet
---

# Cheatsheet

> For the full task inventory with descriptions, see the [Task Reference](/reference/tasks.html).

```shell
deder version

# diagnose setup problems: java, server.properties, stuck server, deder.pkl, plugins, BSP
# see https://sake92.github.io/deder/reference/doctor.html
deder doctor

# shutdown server
deder shutdown
# shutdown all your servers, of every project, from any directory (macOS and Linux)
# this also stops servers that are busy, list them first with --dry-run
deder shutdown --all --dry-run
deder shutdown --all

################ clean module output / caches

deder clean                      # clean all modules
deder clean -m mymodule          # clean specific module
deder clean -m mod1 -m mod2      # clean multiple modules
deder clean -m mod%              # clean modules matching wildcard
deder clean -m mod% -m ~mod-test # exclude module from wildcard match (~ negates)
deder clean -t compile           # clean compile task on all modules
deder clean -m mymodule -t test  # clean test task on specific module

################ new project
deder new my-app                      # Scala 3 app with a test, in my-app/
deder new my-app -t scalajs           # templates: hello (default), scalajs, scalanative, cross, plugin
deder new my-app --package com.example.app
deder new --list

################ import from another build tool
deder import                          # autodetect build tool
deder import --from sbt               # explicit override
deder import --from maven             # Maven, via mvn help:effective-pom
deder import --from scala-cli         # Scala CLI, via scala-cli export
deder import --move-files             # Scala CLI: move main code to src/, tests to test/
# start from an sbt (giter8) template: sbt new <template>, then deder import in it

################ install shell completions
deder complete -s bash -o > ~/.local/share/bash-completion/completions/deder
# open another shell to test it
# also supports zsh, fish, powershell, see https://sake92.github.io/deder/howtos/shell-completions.html

################ explore the build
# list modules
# supports --format json|mermaid|dot
deder modules
# only the selected modules (supports % wildcards and ~ exclusions)
deder modules -m common -m ~example%
# also show what they depend on / what depends on them, up to N hops
deder modules -m common --depth-down 1 --depth-up 2

################
# list tasks
# supports --format json|mermaid|dot
deder tasks

################
# print execution plan for a task
# supports --format json|mermaid|dot
deder plan -m common -t compileClasspath

################
# list configured plugins and their load status
deder plugins


################ run tasks
# by default executes compile on all modules
deder exec

# execute "compile" task explicitly, on all modules
deder exec -t compile
# compile the "common" module
deder exec -t compile -m common
# compile modules that start with "uber"
deder exec -t compile -m uber%
# compile modules that start with "uber", except "uber-test"
deder exec -t compile -m uber% -m ~uber-test

# run the "uber" module
deder exec -t run -m uber
# pass arguments to the app; deder options go before them, `--` separates (required if the first arg looks like an option)
deder exec -t run -m uber -- --port 8080
# run a specific main class
deder exec -t runMain -m uber uber.Main -- --port 8080

# execute "run" in watch mode
deder exec -t run -m frontend --watch
# even in multiple terminals at the same time!!!
deder exec -t run -m backend --watch

# generate an "uber" jar, assembly of all deps and your code
deder exec -t assembly -m uber
java -jar .deder/out/uber/assembly/out.jar

# execute all tests on all test modules
deder exec -t test
# execute tests on "uber-test" module
deder exec -t test -m uber-test
# execute a specific test suite
deder exec -t test uber.MyTestSuite1
# execute test suites that start with "uber"
deder exec -t test uber.%
# execute specific test called "test1" in suite uber.MyTestSuite1
deder exec -t test uber.MyTestSuite1#test1
# rerun only the tests that failed before
deder exec -t test --failed

################ Output
# quiet output: only warnings and errors
deder exec -t compile --log-level warning
# no colors (every command accepts --no-color), or set NO_COLOR=1
deder exec -t compile --no-color
NO_COLOR=1 deder exec -t compile
# when output is not a terminal (pipes, CI), it is plain automatically: no progress redraws

################ Misc
# write BSP config file
deder bsp install

# talk to the server over the Deder Tooling Protocol (JSON-RPC, one message per line)
# see https://sake92.github.io/deder/reference/tooling-protocol.html
echo '{"jsonrpc":"2.0","id":1,"method":"requests/list"}' | deder api

# launch a server-level tool
deder tool                  # list available tools
deder tool tui              # launch the TUI dashboard
deder tool webui -- --port 8080  # launch the web dashboard, passing args to the tool

# fix with scalafix
deder exec -t fix
deder exec -t fixCheck

# format with scalafmt
deder exec -t runMvnApp -m mymodule fmt
deder exec -t runMvnApp -m mymodule fmtCheck

# analyze dependency tree with size metrics and conflict detection
deder exec -t depsTree -m mymodule

# newer versions of declared dependencies and of the Scala version
deder exec -t depsUpdates

# HTML API docs of a module and the modules it depends on, in one site
deder exec -t docSite -m mymodule
```

## Dependency Tree Analysis

The `depsTree` task analyzes transitive dependencies with size metrics and conflict detection.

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

## Custom repositories

Declare extra Maven repositories in `deder.pkl`:

```pkl
repositories {
  new MavenRepository { url = "https://nexus.example.com/releases/" }
}
# includeDefaultRepos = false  # force empty default repos, no local .m2 and Maven Central
```

See [Repositories](/reference/repositories.html) for details.

## Dependency Exclusions

Exclude transitive dependencies at declaration time using Coursier's `,exclude=` syntax:

```pkl
deps {
  "org.example:lib:1.0"
  // exclude a specific transitive dependency:
  "org.other:lib:2.0,exclude=org.example%%transitive-dep"
  // multiple exclusions are comma-separated:
  "org.another:lib:3.0,exclude=org.foo%foo-lib,exclude=org.bar%%bar-lib"
}
```

Use `%%` for Scala cross-versioned modules and `%` for plain Java modules in the exclusion coordinates.
