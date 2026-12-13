#!/bin/bash
set -euo pipefail

mkdir -p docs/static/config
mkdir -p docs/static/config/early-access
mkdir -p docs/static/config-api

# Always include early-access config from main
shopt -s extglob
find config/ -maxdepth 1 -type f ! -name "*Test.pkl" -exec cp {} docs/static/config/early-access \;

# skip early-access tags, as they are already included from main, see above
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  echo "Processing version: $tag"
  mkdir -p docs/static/config/$tag
  # Copy all non-test config files if they exist
  for file in $(git ls-tree -r --name-only $tag:config | grep -v 'Test.pkl'); do
    if git cat-file -e $tag:config/$file 2>/dev/null; then
      git show $tag:config/$file > docs/static/config/$tag/$file
    fi
  done
done

# copy stable config api
cp config-api/DederPlugins.pkl docs/static/config-api/

# Deder Tooling Protocol JSON Schemas: one file per type, indexed by tooling-protocol.json
mkdir -p docs/static/tooling-protocol/early-access
cp tooling-protocol/*.json docs/static/tooling-protocol/early-access/
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  if git cat-file -e "$tag:tooling-protocol" 2>/dev/null; then
    mkdir -p docs/static/tooling-protocol/$tag
    git archive "$tag" tooling-protocol | tar -x --strip-components=1 -C docs/static/tooling-protocol/$tag
  fi
done

flatmark build -i docs
