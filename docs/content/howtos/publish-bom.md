---
layout: howto.html
title: Publish a BOM
---

# Publish a BOM

If you publish several modules, a BOM ("bill of materials") lets users set the version only once.
Add a `BomModule` that lists them:

```pkl
local const bom: BomModule = new {
  id = "bom"
  managedModules {
    core
    http
  }
  pomSettings {
    groupId = "com.example"
    artifactId = "mylibrary-bom"
    // and the rest, same as for other modules
  }
}

modules {
  core
  http
  bom
}
```

`publish` and `publishLocal` then publish it as a POM, without any JARs.
The modules in it must have `publish = true`. They can use different Scala versions and platforms (JVM, Scala.js, Scala Native).

A `BomModule` can't have `deps` or `moduleDeps`. To add more to it, use:

- `forcedVersions` for versions of other libraries, e.g. `"org.slf4j:slf4j-api:2.0.17"`
- `bomDeps` to import other BOMs

Users add the BOM and leave out the versions, see [How to use a BOM](/howtos/dependencies.html#how-to-use-a-bom):

```pkl
bomDeps {
  "com.example:mylibrary-bom:1.0.0"
}
deps {
  "com.example::core"
  "com.example::http"
}
```

Publish the listed modules together with the BOM: `-m bom` publishes only the BOM itself.
