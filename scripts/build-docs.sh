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
for tag in $(git tag --sort=-creatordate | grep '^v'); do
  echo "Processing version: $tag"
  mkdir -p docs/static/config/$tag
  if git cat-file -e "$tag:$CONFIG_DIR" 2>/dev/null; then tag_dir=$CONFIG_DIR; else tag_dir=config; fi
  # Copy all non-test config files if they exist
  for file in $(git ls-tree -r --name-only "$tag:$tag_dir" | grep -v "Test.pkl"); do
    git show "$tag:$tag_dir/$file" > "docs/static/config/$tag/$file"
  done
done

# The unversioned plugin API schema, imported by plugins of Deder 0.26 and older: from the last tag that has it
for tag in $(git tag --sort=-creatordate | grep '^v'); do
  if git cat-file -e "$tag:config/resources/ba/sake/deder/config-api/DederPlugins.pkl" 2>/dev/null; then
    git show "$tag:config/resources/ba/sake/deder/config-api/DederPlugins.pkl" > docs/static/config-api/DederPlugins.pkl
    break
  fi
done

# Deder Tooling Protocol: its OpenRPC document, for main and every release that has one
mkdir -p docs/static/tooling-protocol/early-access
cp tooling-protocol/*.json docs/static/tooling-protocol/early-access/
for tag in $(git tag --sort=-creatordate | grep '^v'); do
  if git cat-file -e "$tag:tooling-protocol" 2>/dev/null; then
    mkdir -p docs/static/tooling-protocol/$tag
    git archive "$tag" tooling-protocol | tar -x --strip-components=1 -C docs/static/tooling-protocol/$tag
  fi
done

flatmark build -i docs
