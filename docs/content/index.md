---
title: Deder Docs
description: Deder Build Tool Docs
pagination:
  enabled: false
---

# Deder

Deder is a config-based, concurrent-first, client-server build tool for JVM projects (Java and Scala).
It uses [Pkl](https://pkl-lang.org/) for configuration, providing type safety, IDE support, and powerful abstraction capabilities.

> **New here?** Start with the [Installation](/tutorials/installation.html) tutorial, then follow the [Quickstart](/tutorials/quickstart.html).
> Already set up? Browse the [Cheatsheet](/reference/cheatsheet.html) for a quick command reference.

## Demos

### Hello World!
<script src="https://asciinema.org/a/1258813.js" id="asciicast-1258813" async="true"></script>

### Watch mode
<script src="https://asciinema.org/a/1258808.js" id="asciicast-1258808" async="true"></script>


## Can it build serious projects?

Yes, and `deder import` writes the build for you: [Guava](https://github.com/google/guava) (1.4 million tests), [Netty](https://github.com/netty/netty), [lila](https://github.com/lichess-org/lila) (the Lichess server, 172 modules), [Jackson Databind](https://github.com/FasterXML/jackson-databind), [Gson](https://github.com/google/gson), [Dropwizard](https://github.com/dropwizard/dropwizard), [Commons Lang](https://github.com/apache/commons-lang), [jsoup](https://github.com/jhy/jsoup) and [more](https://github.com/sake92/deder/tree/main/examples/real-world).  
Every week [CI](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) imports them from sbt or Maven, compiles them and runs their tests. A few need small edits after the import, and some build plugins have to be added by hand.


## Key Concepts

**Project** is the root directory where your build configuration lives (usually the git repo root).

**Modules** are subprojects within your project (like `common`, `frontend`, `backend`, etc.).
They can depend on each other, forming a directed acyclic graph (DAG).

**Tasks** are operations that can be performed on modules (like `compile`, `run`, `test`).
Each module type has a predefined set of tasks available.
They also form a directed acyclic graph (DAG).

## Site Map
- [Tutorials](/tutorials) — step-by-step guides to get things working
  {% for tut in site.data.project.tutorials %}- [{{ tut.label }}]({{ tut.url}})
  {% endfor %}
- [How Tos](/howtos) — goal-oriented recipes for specific tasks
    {% for tut in site.data.project.howtos %}- [{{ tut.label }}]({{ tut.url}})
    {% endfor %}
- [Reference](/reference) — complete descriptions of commands, config, and built-in tasks
  {% for tut in site.data.project.references %}- [{{ tut.label }}]({{ tut.url}})
  {% endfor %}
- [Philosophy](/philosophy) — design rationale and background reading
  {% for tut in site.data.project.philosophies %}- [{{ tut.label }}]({{ tut.url}})
  {% endfor %}


## IDE setup

Use [Metals](https://scalameta.org/metals/), IntelliJ, or [Basamake](https://sake92.github.io/basamake/) if you want something lightweight.
See [Set up your IDE](/howtos/ide.html).


## Tips & Tricks

Generate an SVG of the dependency graph for a specific task:
```shell
deder plan -m common -t compileClasspath -f dot | dot -Tsvg > bla.svg
deder modules -f mermaid | mmdc -i - -o modules.svg
```
