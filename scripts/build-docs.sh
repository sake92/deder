#!/bin/bash
set -euo pipefail

mkdir -p docs/static/config
mkdir -p docs/static/config/early-access
mkdir -p docs/static/config-api

# The config schemas: config/resources/ba/sake/deder/config/ since v0.26.0, config/ before
CONFIG_DIR=config/resources/ba/sake/deder/config

# Always include early-access config from main
cp "$CONFIG_DIR"/*.pkl docs/static/config/early-access/

# skip early-access tags, as they are already included from main, see above
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  echo "Processing version: $tag"
  mkdir -p docs/static/config/$tag
  if git cat-file -e "$tag:$CONFIG_DIR" 2>/dev/null; then tag_dir=$CONFIG_DIR; else tag_dir=config; fi
  # Copy all non-test config files if they exist
  for file in $(git ls-tree -r --name-only "$tag:$tag_dir" | grep -v "Test.pkl"); do
    git show "$tag:$tag_dir/$file" > "docs/static/config/$tag/$file"
  done
done

# The unversioned plugin API schema, imported by plugins of Deder 0.26 and older: from the last tag that has it
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  if git cat-file -e "$tag:config/resources/ba/sake/deder/config-api/DederPlugins.pkl" 2>/dev/null; then
    git show "$tag:config/resources/ba/sake/deder/config-api/DederPlugins.pkl" > docs/static/config-api/DederPlugins.pkl
    break
  fi
done

# The Deder config Pkl packages (package://sake92.github.io/deder/config@<version>), for every release that has one.
# Packages are immutable: users' PklProject.deps.json pins their checksums. `pkl project package` is reproducible
# with the same Pkl version, so each deploy rebuilds them from the tags, and a checksum that differs from the
# published one fails the deploy instead of breaking every project that uses that version.
PKG_TMP=$(mktemp -d)
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  git cat-file -e "$tag:$CONFIG_DIR/PklProject" 2>/dev/null || continue
  version="${tag#v}"
  echo "Packaging Deder config $version"
  mkdir -p "$PKG_TMP/$tag"
  git archive "$tag" "$CONFIG_DIR" | tar -x -C "$PKG_TMP/$tag"
  DEDER_PKL_VERSION="$version" pkl project package --output-path "docs/static" "$PKG_TMP/$tag/$CONFIG_DIR"
  published=$(curl -fsSL "https://sake92.github.io/deder/config@$version" 2>/dev/null | jq -r '.packageZipChecksums.sha256' || true)
  if [[ -n "$published" ]]; then
    built=$(jq -r '.packageZipChecksums.sha256' "docs/static/config@$version")
    if [[ "$built" != "$published" ]]; then
      echo "::error::Deder config package $version rebuilt with checksum $built, but $published is published" >&2
      exit 1
    fi
  fi
done
rm -rf "$PKG_TMP"

# Deder Tooling Protocol: its OpenRPC document, for main and every release that has one
mkdir -p docs/static/tooling-protocol/early-access
cp tooling-protocol/*.json docs/static/tooling-protocol/early-access/
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  if git cat-file -e "$tag:tooling-protocol" 2>/dev/null; then
    mkdir -p docs/static/tooling-protocol/$tag
    git archive "$tag" tooling-protocol | tar -x --strip-components=1 -C docs/static/tooling-protocol/$tag
  fi
done

flatmark build -i docs
