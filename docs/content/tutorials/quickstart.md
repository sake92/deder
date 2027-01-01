---
layout: tutorial.html
title: Quickstart Guide
description: Deder Quickstart Guide
---

# Quickstart Guide

## Create a Project

The quickest start is `deder new`, which creates a project from a template:

```bash
deder new my-app
cd my-app
deder exec -t test
```

It creates a Scala 3 app with a test, a `deder.pkl` and a `.gitignore`. Other templates:

```bash
deder new my-app -t scalajs        # Scala.js app, runs on Node.js
deder new my-app -t scalanative    # Scala Native app
deder new my-lib -t cross          # library for Scala 2.13 and 3, on JVM, Scala.js and Scala Native
deder new my-plugin -t plugin      # Deder plugin
deder new --list                   # list the templates
```

The code goes in package `myapp` (the name without `-` and `_`), or the one you pass with `--package com.example.app`.

To import an existing [sbt](/howtos/import-sbt.html), [Maven](/howtos/import-maven.html) or [Scala CLI](/howtos/import-scala-cli.html) project instead, run `deder import` in it. To start from an sbt (giter8) template,
create the project with `sbt new <template>` and then run `deder import` in it.

## Or Write the Build File Yourself

Create a `PklProject` file in your project root. It declares the Deder version, as the version of the Deder config
Pkl package (see [PklProject](/reference/pkl-project.html)):

```pkl
amends "pkl:Project"

dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.29.0" }
}
```

and a `deder.pkl` file next to it:

```pkl
amends "@deder/DederProject.pkl"

local const myModules = new CreateScalaModules {
  root = "my-module"
  template = new {
    scalaVersion = "3.7.4"
    mainClass = "mymodule.Main"
  }
  testTemplate = (template.asTest()) {
    deps {
      "org.scalameta::munit:1.3.6"
    }
  }
}.get

modules {
  ...myModules.all
}
```

This assumes you have a project folder structure like this (the [flat-style layout](/reference/project-layout.html#flat-style-default)):

```
deder.pkl
my-module/
├── src/
│   └── Main.scala
└── test/
    └── src/
        └── MainTest.scala
```

with `my-module/src/Main.scala`:

```scala
package mymodule

@main def Main() =
  println(greeting("world"))

def greeting(name: String) = s"Hello $name!"
```

and `my-module/test/src/MainTest.scala`:

```scala
package mymodule

class MainTest extends munit.FunSuite {
  test("greeting") {
    assertEquals(greeting("Deder"), "Hello Deder!")
  }
}
```

The commands below use the module `my-module`. If you used `deder new`, run `deder modules` to see the names of yours.

## Run Your First Task

```bash
# Compile all modules
deder exec -t compile

# default task is compile, no need to specify it
deder exec
```

## Explore Your Build

```bash
# List all modules
deder modules

# List all available tasks
deder tasks

# See the execution plan for a specific task
deder plan -m my-module -t compile
```

## Run More Tasks

```bash
# Run the main class of my-module
deder exec -t run -m my-module

# Watch mode - recompile automatically when source files change
deder exec -t compile -m my-module --watch

# Run tests
deder exec -t test -m my-module-test
```
