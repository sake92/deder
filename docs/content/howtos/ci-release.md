---
layout: howto.html
title: Release to Maven Central from GitHub Actions
---

# Release to Maven Central from GitHub Actions

This sets up releases like sbt-ci-release does: push a Git tag `v1.2.3`, and GitHub Actions publishes version
`1.2.3` of your library to Maven Central. It needs four GitHub secrets, set up once.

## 1. Sonatype account and namespace

1. Sign in at [central.sonatype.com](https://central.sonatype.com).
2. Register your namespace (your `groupId`). Signing in with GitHub verifies `io.github.<your-user>` for you;
   for a domain like `com.example` you verify it with a DNS record.
3. Generate a user token (under your account). It is a username and password pair:
   these are `SONATYPE_USERNAME` and `SONATYPE_PASSWORD`, not your login.

## 2. PGP key

Maven Central requires signed artifacts. Create a key for CI, with a passphrase:

```shell
gpg --gen-key
gpg --list-secret-keys --keyid-format=long   # the long key ID, e.g. 1234ABCD5678EF90
```

Publish the public key, so Maven Central can check signatures:

```shell
gpg --keyserver keyserver.ubuntu.com --send-keys 1234ABCD5678EF90
```

The secret key goes into a secret as base64:

```shell
gpg --armor --export-secret-keys 1234ABCD5678EF90 | base64        # macOS
gpg --armor --export-secret-keys 1234ABCD5678EF90 | base64 -w0    # Linux
```

This is `PGP_SECRET`, and the key's passphrase is `PGP_PASSPHRASE`.

## 3. GitHub secrets

Add the four secrets under the repository's *Settings → Secrets and variables → Actions*, or with the
[GitHub CLI](https://cli.github.com):

```shell
gh secret set SONATYPE_USERNAME
gh secret set SONATYPE_PASSWORD
gpg --armor --export-secret-keys 1234ABCD5678EF90 | base64 | gh secret set PGP_SECRET
gh secret set PGP_PASSPHRASE
```

Deder reads them from `DEDER_SONATYPE_*` environment variables, set in the workflow below.
`SONATYPE` is the `id` of the publish repository (`sonatype` by default), see the
[publishing tutorial](/tutorials/publishing.html#publish-to-sonatype-maven-central).

## 4. Configure the modules

In `deder.pkl`, set `publish = true` and `pomSettings` on each module to publish, as in the
[publishing tutorial](/tutorials/publishing.html), but **leave `pomSettings.version` unset**:
Deder then takes the version from the Git tag. Check it locally:

```shell
deder exec -t version -m mylib       # e.g. 0.1.1-SNAPSHOT
deder exec -t publishLocal -m mylib  # builds and publishes to ~/.m2, without signing
```

## 5. The workflow

Save as `.github/workflows/release.yaml`:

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
          fetch-depth: 0   # all tags, for the version
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 21
      - uses: Homebrew/actions/setup-homebrew@main
      - run: brew install sake92/tap/deder
      - run: deder exec -t test
      - run: deder exec -t publishLocal -m mylib   # build everything before uploading anything
      - run: deder exec -t publish -m mylib
```
{% endraw %}

Replace `mylib` with your publishable modules, e.g. `-m mylib -m mylib-extras`, or `-m mylib%`, in both commands.

Each module is uploaded separately. The `publishLocal` step makes sure that all of them build and package first, so a
module that doesn't compile can't leave you with a partial release.

## 6. Release

```shell
git tag v0.1.0
git push origin v0.1.0
```

Deder uploads the release and Maven Central publishes it once its checks pass, usually within minutes.
Deder doesn't wait for that: it prints the deployment ID of each module. If a release doesn't show up, check its status at
[central.sonatype.com](https://central.sonatype.com/publishing/deployments).

## Extend an expired key

`gpg` gives new keys an expiry date by default. Deder refuses to sign with an expired key, before uploading anything.
Extend the key, using its fingerprint from the error message, and publish it again:

```shell
gpg --quick-set-expire <fingerprint> 2y
gpg --keyserver keyserver.ubuntu.com --send-keys <fingerprint>
```

The expiry date is part of the exported key, so update the secret too, in every repository that uses it:

```shell
gpg --armor --export-secret-keys <fingerprint> | base64 | gh secret set PGP_SECRET
```

If you extended the key before but still get the error, `PGP_SECRET` is an old export: only the last step is needed.

## Snapshots

To also publish `-SNAPSHOT` versions from `main`, see
[Publish with Git-driven versioning](/howtos/publish-git-versions.html#workflows).
Snapshots go to Sonatype's snapshot repository, which you enable for your namespace on central.sonatype.com.
