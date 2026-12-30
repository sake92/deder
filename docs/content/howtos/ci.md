---
layout: howto.html
title: Build and test in CI
---

# Build and test in CI

This GitHub Actions workflow runs the tests for every push and pull request. Save it as `.github/workflows/ci.yaml`:

{% raw %}
```yaml
name: CI
on:
  push:
    branches: [main]
  pull_request:

jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v5
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 21
      - uses: coursier/cache-action@v7      # downloaded dependencies
        with:
          extraFiles: '["deder.pkl"]'       # a new cache when the build changes
      - uses: Homebrew/actions/setup-homebrew@main
      - run: brew install sake92/tap/deder
      - run: deder exec -t test
```
{% endraw %}

To publish from CI, see [Release to Maven Central](/howtos/ci-release.html) and
[Publish with Git-driven versioning](/howtos/publish-git-versions.html).

## What is different in CI

When the `CI` environment variable is set, as in GitHub Actions:

- `semanticdbEnabled` is `false`, set it to `true` if you run semantic [Scalafix](/howtos/scalafix.html) rules
- `bspEnabled` is `false`
- the options from [`DederTpolecat` and `DederTypelevel`](/howtos/scalac-options.html) make warnings fail the build

## Test reports

Enable [JUnit XML reports](/reference/testing.html#junit-xml-reports) in your test modules, and upload them, also when tests fail:

```yaml
      - uses: actions/upload-artifact@v7
        if: always()
        with:
          name: test-reports
          path: .deder/out/**/reports/junit/TEST-*.xml
          include-hidden-files: true   # .deder is hidden
```

## Reuse compiled classes

You can also cache `.deder/out` between runs, so that only what changed is compiled.
Read [Copying `.deder/out`](/reference/caching.html#copying-dederout) first: keep a cache per OS, and stop the server with
`deder shutdown` before it is saved.
