---
layout: reference.html
title: PklProject and Pkl packages
---

# PklProject and Pkl packages

Deder's config schema is published as a [Pkl package](https://pkl-lang.org/main/current/language-reference/index.html#projects),
and so are the config schemas of plugins. A project declares the packages it uses in a `PklProject` file, next to `deder.pkl`:

```pkl
amends "pkl:Project"

dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.28.0" }
}
```

and `deder.pkl` imports them by name, without URLs or versions:

```pkl
amends "@deder/DederProject.pkl"
```

`deder new` and `deder import` create both files. This is Pkl's own project mechanism, so the `pkl` CLI and Pkl
editor plugins understand it too.

## Migrating from `amends` URLs

Deder 0.27 and older read the schema from a URL. To move a project to the packages:

1. Create `PklProject` next to `deder.pkl`, as above, with the Deder version you upgrade to.
2. In `deder.pkl`, replace `amends "https://sake92.github.io/deder/config/<version>/DederProject.pkl"` with
   `amends "@deder/DederProject.pkl"`, and the same for other imports from that URL (`@deder/DederTpolecat.pkl`, ...).
3. Add the packages of your plugins to `PklProject` and import them by name, see [Plugins](#plugins). Plugins need a
   version built on the Deder config package.

## The Deder version

The version of the `deder` package is the Deder version of the project: the client downloads and starts that server.
To upgrade Deder, change it in `PklProject`; the next CLI command restarts the server with the new version.
`version` in [.deder/server.properties](/reference/server-properties.html) overrides it, e.g. `version=early-access`.

## The lock file

Deder resolves the dependencies into `PklProject.deps.json`, Pkl's lock file, with the exact versions and the checksums of
the packages. Commit both files. Deder resolves again when you change the dependencies in `PklProject`, or when the lock
file no longer satisfies them. You don't need the `pkl` CLI for that.

Within one major version, Pkl picks the newest version any package asks for: if your project declares `deder/config@0.28.0`
and a plugin was built on `0.29.0`, the project uses `0.29.0`. Different major versions are separate packages. A plugin
built for another major Deder version fails with an error that names it.

## Caching and offline builds

Packages are downloaded once and cached in `pkl/` of Deder's [global cache directory](/reference/files-layout.html#global-cache), shared by all projects. They are immutable: a version
never changes once published, so the cache is never refreshed. Once the lock file is resolved and its packages are
cached, Deder needs no network for the config, also after a restart.

Resolving again (after changing `PklProject`) needs the network, because Pkl looks up the available versions.

## Plugins

A plugin publishes its config schema as a Pkl package that depends on `deder/config`. Add it to `PklProject`:

```pkl
dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.28.0" }
  ["build-info"] { uri = "package://sake92.github.io/deder-plugins/pkl/build-info@0.9.0" }
}
```

and import it by name in `deder.pkl`:

```pkl
import "@build-info/BuildInfoPlugin.pkl" as BI
```

Import plugin schemas only by name. An absolute `import "package://..."` bypasses the resolution, and Deder's plugin
types then come from two versions of the package, which Pkl reports as a type mismatch.

A plugin you develop locally is a local dependency, by the path of its `PklProject`:

```pkl
dependencies {
  ["my-plugin"] = import("../my-plugin/pkl/PklProject")
}
```

See [Plugins](/howtos/plugins.html) for writing one.

## Mirrors and proxies

`pklHttpRewrites` in [.deder/server.properties](/reference/server-properties.html) rewrites the URLs Pkl downloads
packages from, e.g. to a mirror. Deder's config package is fetched from two hosts: the package metadata from
`sake92.github.io` (GitHub Pages) and the package zip from `github.com` (a GitHub release). A mirror needs both, plus
the hosts of the plugin packages you use (e.g. `pkg.pkl-lang.org`):

```properties
pklHttpRewrites=https://sake92.github.io/=https://mirror.example.com/pages/,https://github.com/=https://mirror.example.com/github/
```

Packages are checked against their SHA-256 checksums (the zip's is in the metadata, the metadata's in
`PklProject.deps.json`), so a mirror has to serve the files byte for byte.
