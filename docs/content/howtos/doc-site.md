---
layout: howto.html
title: API docs site
---

# API docs site

`docSite` generates HTML API docs for a module and for all the modules it depends on (`moduleDeps`), in one site
with links between them:

```shell
deder exec -t docSite -m app
# .deder/out/app/docSite/site/index.html
```

For a library made of several modules, run it on the module that depends on the others. If there is none,
add a module just for the docs, that lists the others in `moduleDeps`:

```pkl
local const docs: ScalaModule = new {
  id = "docs"
  scalaVersion = "3.7.4"
  moduleDeps {
    core
    http
    json
  }
}
```

- Scala 3 modules are documented from their `.tasty` files, Scala 2 modules from their sources.
  When the site has Scala modules, Java sources aren't documented.
- All Scala modules in the site must be on one Scala version line (3, 2.13 or 2.12). The newest version among them
  runs Scaladoc. For cross-built modules, run `docSite` on one variant.
- A site of only Java modules is built with javadoc.
- The doc tools see the same classpath as the compiler, `compileOnlyDeps` included. Scaladoc for Scala 2
  type-checks the sources, so it also gets the modules' `scalacOptions` (without `-Werror` / `-Xfatal-warnings`) and
  compiler plugins. javadoc runs with doclint off.
- Errors reported by Scaladoc or javadoc fail the task. Scaladoc prints its errors to `.deder/logs/server.log`.
- The result is cached and regenerated when any of the modules changes, also when only a doc comment changes.

To publish the site, copy the `site` folder to your docs hosting, e.g. GitHub Pages.

`docSite` is separate from `javadocJar`, the per-module `-javadoc.jar` that `publish` uploads to Maven Central.
