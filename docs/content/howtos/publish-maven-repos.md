---
layout: howto.html
title: Publish to Nexus, Artifactory or GitHub Packages
---

# Publish to Nexus, Artifactory or GitHub Packages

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

## GitHub Packages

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

## Using the published artifacts

Add the repository to the consuming project's `repositories`, see [Repositories](/reference/repositories.html).
Reading from GitHub Packages needs a token too, even for public packages (`read:packages` scope).
