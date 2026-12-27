---
layout: howto.html
title: Publish with Git-driven versioning
---

# Publish with Git-driven versioning

When `pomSettings.version` is not set, Deder derives the version from the nearest Git tag (`v1.2.3` or `1.2.3`):

| Git state | Version |
|---|---|
| exactly on tag `v0.7.1`, clean working tree | `0.7.1` |
| commits after `v0.7.1`, or uncommitted changes | `0.7.2-SNAPSHOT` |
| exactly on pre-release tag `v1.0.0-rc.1`, clean working tree | `1.0.0-rc.1` |
| commits after `v1.0.0-rc.1`, or uncommitted changes | `1.0.0-SNAPSHOT` |
| no matching tag, or Git not available | `0.1.0-SNAPSHOT` |

Check it with `deder exec -t version -m mylib`.

This example publishes snapshots from `main` and releases from tags using GitHub Actions and Sonatype. It assumes your publishable modules have publishing and POM metadata configured and use a shared module template. See the [publishing tutorial](/tutorials/publishing.html) for the initial setup.

Use `-SNAPSHOT` versions to test changes and integrations during development, and publish stable versions when they are ready for release. This also helps avoid unnecessary stable releases: [Maven Central publishing limits](https://central.sonatype.org/publish/maven-central-publishing-limits/) track release count, file count, and release size.

## The tag race, and snapshot mode

A Git-derived version depends on which tags the checkout sees. If you tag a commit while its `main` workflow is still running, a job that checks out the repository *after* the tag was pushed resolves `0.7.1` instead of `0.7.2-SNAPSHOT`, and your snapshot workflow publishes a release.

Set `DEDER_VERSION_SNAPSHOT=true` to make Git-derived versions always snapshots:

| Git state | Version with `DEDER_VERSION_SNAPSHOT=true` |
|---|---|
| exactly on tag `v0.7.1`, clean working tree | `0.7.2-SNAPSHOT` |
| commits after `v0.7.1`, or uncommitted changes | `0.7.2-SNAPSHOT` |
| on or after pre-release tag `v1.0.0-RC1` | `1.0.0-SNAPSHOT` |

Set it in the workflow that publishes snapshots, and leave it unset in the workflow that publishes releases from tags. Then no tag can turn a snapshot build into a release, and you don't need to resolve the version in one job and pass it to the others.

Deder reads `DEDER_VERSION_SNAPSHOT` from the environment of each `deder` CLI command, so it takes effect without restarting the server:
```shell
deder exec -t version -m mylib                              # 0.7.1 (on tag v0.7.1)
DEDER_VERSION_SNAPSHOT=true deder exec -t version -m mylib  # 0.7.2-SNAPSHOT
```
IDE (BSP) requests use the environment the server was started with.

An explicitly set `pomSettings.version` always wins; snapshot mode only changes Git-derived versions.

## Configure the shared module template

Pick the publish repository with the same variable:

```pkl
local const publishRepo = if (read?("env:DEDER_VERSION_SNAPSHOT") == "true")
  new SonatypeSnapshotRepo { id = "sonatype" }
else
  new SonatypeCentralRepo { id = "sonatype" }

// Add this to your existing shared module template,
// keep the other required POM settings, such as groupId and artifactId.
// Leave pomSettings.version unset, so the version comes from Git.
publishTo = publishRepo
```

Unlike the version, `read("env:...")` in `deder.pkl` is evaluated with the environment the Deder server started with (see [environment variables](/howtos/env-vars.html)). In CI each job starts its own server, so setting the variable for the whole workflow is enough.

## Workflows

Snapshots from `main`:

{% raw %}
```yaml
name: CI
on:
  push:
    branches: [main]
  pull_request:

env:
  DEDER_VERSION_SNAPSHOT: true

jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v5
        with:
          fetch-depth: 0
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 21
      - uses: Homebrew/actions/setup-homebrew@main
      - run: brew install sake92/tap/deder
      - run: deder exec -t compile
      - run: deder exec -t test

  publish-snapshots:
    needs: test
    if: github.event_name == 'push' && github.ref == 'refs/heads/main'
    runs-on: ubuntu-latest
    env:
      DEDER_SONATYPE_USERNAME: ${{ secrets.SONATYPE_USERNAME }}
      DEDER_SONATYPE_PASSWORD: ${{ secrets.SONATYPE_PASSWORD }}
    steps:
      - uses: actions/checkout@v5
        with:
          fetch-depth: 0
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 21
      - uses: Homebrew/actions/setup-homebrew@main
      - run: brew install sake92/tap/deder
      - run: deder exec -t publish -m mylib
```
{% endraw %}

Releases from tags:

{% raw %}
```yaml
name: Release
on:
  push:
    tags: ['v*']

jobs:
  publish:
    runs-on: ubuntu-latest
    env:
      DEDER_SONATYPE_USERNAME: ${{ secrets.SONATYPE_USERNAME }}
      DEDER_SONATYPE_PASSWORD: ${{ secrets.SONATYPE_PASSWORD }}
      DEDER_SONATYPE_PGP_SECRET: ${{ secrets.PGP_SECRET }}
      DEDER_SONATYPE_PGP_PASSPHRASE: ${{ secrets.PGP_PASSPHRASE }}
    steps:
      - uses: actions/checkout@v5
        with:
          fetch-depth: 0
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 21
      - uses: Homebrew/actions/setup-homebrew@main
      - run: brew install sake92/tap/deder
      - run: deder exec -t compile
      - run: deder exec -t test
      - run: deder exec -t publish -m mylib
```
{% endraw %}

Replace `mylib` with a publishable module ID and adjust the publish selector for your project.

Checking out tag `v0.7.1` always resolves version `0.7.1`, as long as `pomSettings.version` is unset and `DEDER_VERSION_SNAPSHOT` is not set in the release workflow.

If you tag a commit while its `main` workflow is still running, that workflow publishes `0.7.1-SNAPSHOT` or `0.7.2-SNAPSHOT`, depending on whether its checkout saw the tag. Both are snapshots, and the tag workflow publishes `0.7.1`. Separate `main` workflows can still publish the same snapshot version out of order; add CI coordination (for example a `concurrency` group) if the snapshot must always represent the newest commit.
