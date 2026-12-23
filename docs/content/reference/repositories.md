---
layout: reference.html
title: Custom Repositories
---

# Custom Repositories

By default, Deder resolves dependencies from Maven Central, the local Maven
repository (`~/.m2/repository`), and the local Ivy2 cache. To pull artifacts
from an internal Nexus/Artifactory, a public mirror, JitPack, Sonatype
snapshots, or an on-disk Maven layout, declare them in your `deder.pkl`:

```pkl
repositories {
  new MavenRepository { url = "https://nexus.mycompany.com/repository/maven-releases/" }
  new MavenRepository { url = "https://jitpack.io" }
}
```

## Resolution order

Repositories are tried in this order:

1. Your declared `repositories`, in the order they appear in `deder.pkl`.
2. Coursier's defaults: the local Ivy2 cache (`~/.ivy2/local`) and Maven Central
   (or what `COURSIER_REPOSITORIES` says).
3. The local Maven repository (`~/.m2/repository`), so artifacts installed via
   `publishLocal` are available without extra configuration.

`~/.m2` comes last because Maven often leaves only the POM of an artifact
there, without its JAR. A repository that has the POM is also where the JAR is
taken from, so before Maven Central such an entry would break the build or drop
the JAR from the classpath. sbt and Mill don't use `~/.m2` by default at all.
As a consequence, a version you `publishLocal` that also exists in Maven Central
comes from Maven Central: publish under a new version (e.g. a `-SNAPSHOT`) to
use your local build.

For a full local-publish flow, see:

- [Publishing Tutorial](/tutorials/publishing.html#publish-to-local-maven-repository)
- [Dependencies how-to](/howtos/dependencies.html#using-dependencies-from-publishlocal)

"Custom first" means lookups for internal artifacts resolve against your
Nexus before Deder hits Maven Central — faster on a LAN, no 404 noise, no
leaking internal `groupId`s to the public repo.

## Disabling default repositories

For air-gapped or strict-internal-only setups, turn off the defaults:

```pkl
repositories {
  new MavenRepository { url = "https://nexus.mycompany.com/repository/maven-public/" }
}

includeDefaultRepos = false
```

Deder will refuse to load the project if `includeDefaultRepos = false` and
`repositories` is empty.

If you disable defaults and still want to consume artifacts from `publishLocal`,
add your local Maven repo explicitly:

```pkl
repositories {
  new MavenRepository { url = "file:///home/your-user/.m2/repository" }
}

includeDefaultRepos = false
```

## Local directories

Use a `file://` URL with a Maven-layout directory:

```pkl
repositories {
  new MavenRepository { url = "file:///abs/path/to/local-repo" }
}
```

## Credentials

Deder does not store or read credentials. For authenticated repositories,
configure Coursier's own credential mechanisms — Deder will pick them up
transparently:

- `~/.config/coursier/credentials.properties`
- The `COURSIER_CREDENTIALS` environment variable

See
[Coursier's credentials documentation](https://get-coursier.io/docs/other-credentials)
for syntax.

Coursier sends credentials only over `https://` unless told otherwise. For a plain `http://` repository
(e.g. a Nexus on your machine), use the properties format with `https-only=false`,
in `~/.config/coursier/credentials.properties` or in a file `COURSIER_CREDENTIALS` points to:

```properties
nexus.host=localhost
nexus.username=admin
nexus.password=...
nexus.https-only=false
```

The inline `COURSIER_CREDENTIALS="host user:password"` form works for `https://` repositories, e.g.
`COURSIER_CREDENTIALS="maven.pkg.github.com myuser:$(gh auth token)"` for GitHub Packages.
