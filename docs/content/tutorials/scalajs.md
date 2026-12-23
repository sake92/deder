---
layout: tutorial.html
title: Scala.js Tutorial
description: Deder Scala.js Tutorial
---

# Scala.js Tutorial

> To start from a working project, run `deder new my-app -t scalajs`: it creates the build, some code and a test.

Create a `deder.pkl` file in your project root:

```pkl
amends "https://sake92.github.io/deder/config/early-access/DederProject.pkl"

local const frontend: ScalaJsModule = new {
  id = "frontend"
  scalaVersion = "3.7.1"
  scalaJsVersion = "1.22.0"
  moduleKind = "es-module"
  deps {
    "org.scala-js::scalajs-dom::2.2.0"
  }
}

modules {
  frontend
}
```

Run in watch mode:
```bash
deder exec -m frontend -t fastLinkJs -w
```

The output will be in `.deder/out/frontend/fastLinkJs/main.js`.  
You can include this in an HTML page to run your Scala.js code in the browser.

## Scala.js versions

Set `scalaJsVersion` to the version your project needs, any Scala.js `1.x` is supported.
Deder links with its own newer Scala.js linker (currently 1.22.0) when the module's version is older, since newer linkers read older IR.
A newer version than that is linked with the module's own version.

For a more elaborate example, you can check out the [Example with Vite + Sharaf backend](https://github.com/sake92/deder/tree/main/examples/scalajs)
