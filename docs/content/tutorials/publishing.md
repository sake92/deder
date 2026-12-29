---
layout: tutorial.html
title: Publishing Tutorial
description: Deder Publishing Tutorial
---

# Publishing Tutorial

Make a minimal `deder.pkl` file in your project root:

```pkl
amends "@deder/DederProject.pkl"

local const mylibrary = new ScalaModule {
  scalaVersion = "3.7.1"
  id = "mylibrary"
  deps {
    "ba.sake::sharaf-undertow:0.13.0"
  }
  // enables the `publish` and `publishLocal` tasks
  publish = true
  pomSettings {
    groupId = "com.example"
    artifactId = "deder-example-library"
    version = "0.0.1-SNAPSHOT"
    name = "Deder Publish Example"
    description = "Deder example library"
    url = "https://github.com/myuser/deder-example-library"
    licenses {
      new PomLicense {
        name = "MIT License"
        url = "http://www.opensource.org/licenses/mit-license.php"
      }
    }
    developers {
      new PomDeveloper {
        id = "myuser"
        name = "My User"
        email = "myuser@example.com"
      }
    }
    scm {
      url = "https://github.com/myuser/mylib"
      connection = "scm:git:git://github.com/myuser/mylib.git"
    }
  }
}

modules {
  mylibrary
}
```

All this information is necessary for publishing to Maven Central.
See the official [Sonatype Central Repository documentation](https://central.sonatype.org/publish/requirements/#required-pom-metadata/) for more details.

> You can also publish to Nexus, Artifactory or GitHub Packages, see [below](#publish-to-nexus-artifactory-or-github-packages).

### Git driven versioning

You can also use git driven versioning to automatically set the version based on your git tags.
To do this, you need to **remove the version** from `pomSettings`.
Deder will automatically set the version based on the latest semver-based git tag (with optional `v` prefix).

- `1.0.0` -> `1.0.0`
- `v1.0.0` -> `1.0.0`
- `1.0.0` with uncommitted changes -> `1.0.1-SNAPSHOT`
- `1.0.0` with a few committed changes -> `1.0.1-SNAPSHOT`

Set `DEDER_VERSION_SNAPSHOT=true` to always get a `-SNAPSHOT` version, even on a tagged commit (`1.0.0` -> `1.0.1-SNAPSHOT`).
Use it in CI workflows that publish snapshots, see [Publish with Git-driven versioning](/howtos/publish-git-versions.html).

## Publish to Local Maven Repository

To publish to your local `.m2` repository, run the following command:
```shell
deder exec -t publishLocal
```

> For `publishLocal` purposes, only `groupId`, `artifactId`, `version`, `name` are needed.
> Like `publish`, the `publishLocal` task exists only on modules with `publish = true`.

After running this command, you can find the published artifact in your local `.m2` repository, located at `~/.m2/repository/com/example/deder-example-library_3/0.0.1-SNAPSHOT/`.
Then you can use it in other projects by adding the dependency:
```pkl
deps {
  "com.example::deder-example-library:0.0.1-SNAPSHOT"
}
```

## Publish to Sonatype Maven Central

To publish to Sonatype Maven Central, credentials can come from env vars following the pattern
`DEDER_<REPO_ID>_<FIELD>` (uppercased, `-` replaced with `_`).
With `id = "sonatype"` (default one), set these:
```shell
export DEDER_SONATYPE_USERNAME="..."
export DEDER_SONATYPE_PASSWORD="..."
export DEDER_SONATYPE_PGP_SECRET="..."
export DEDER_SONATYPE_PGP_PASSPHRASE="..."
```

If this is your first time publishing to Sonatype, you need to create an account and set up your PGP keys,
see [Release to Maven Central from GitHub Actions](/howtos/ci-release.html), which also sets up releases from Git tags.

Then you can run the following command to publish your library:
```shell
deder exec -t publish
```

For a full example, you can check out the [publish example](https://github.com/sake92/deder/tree/main/examples/publish).

## Publish a BOM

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

## Publish to Nexus, Artifactory or GitHub Packages

Use `MavenRepo` for any other Maven repository:
```pkl
publishTo = new MavenRepo {
  id = "nexus"
  url = "https://nexus.example.com/repository/maven-releases"
}
```

Credentials are a username and password, from `DEDER_<REPO_ID>_USERNAME` and `DEDER_<REPO_ID>_PASSWORD`
or from a `BasicAuthCredentials` entry with the same `id` in `~/.deder/credentials.pkl`:
```shell
export DEDER_NEXUS_USERNAME="..."
export DEDER_NEXUS_PASSWORD="..."
deder exec -t publish
```

Deder deploys the way `mvn deploy` does: it uploads checksums and `maven-metadata.xml`,
and gives SNAPSHOT versions timestamped file names.
Some repositories, such as Nexus 3, do not generate the metadata themselves, and tools that list versions need it.
Artifacts are not PGP signed. Most repositories do not need signatures; Sonatype Central does.

Repositories usually keep releases and snapshots apart, e.g. `maven-releases` and `maven-snapshots` in Nexus,
and refuse a release version that was already published.

### GitHub Packages

The URL names the repository the packages belong to:
```pkl
publishTo = new MavenRepo {
  id = "github"
  url = "https://maven.pkg.github.com/OWNER/REPO"
}
```

In GitHub Actions, the workflow's `GITHUB_TOKEN` can publish to its own repository:
{% raw %}
```yaml
permissions:
  contents: read
  packages: write
steps:
  # ...
  - run: deder exec -t publish
    env:
      DEDER_GITHUB_USERNAME: ${{ github.actor }}
      DEDER_GITHUB_PASSWORD: ${{ secrets.GITHUB_TOKEN }}
```
{% endraw %}

From your machine, use a personal access token (classic) with the `write:packages` scope:
GitHub Packages does not accept fine-grained tokens for Maven.
If you use the GitHub CLI, `gh auth refresh -s write:packages` adds the scope, and `gh auth token` prints the token.

### Using the published artifacts

Add the repository to the consuming project's `repositories`, see [Repositories](/reference/repositories.html).
Reading from GitHub Packages needs a token too, even for public packages (`read:packages` scope).
