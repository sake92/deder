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

# Deder Tooling Protocol JSON Schemas: one file per type, and all of them bundled in tooling-protocol.json
publish_tooling_protocol() { # <schema dir> <version>
  local target=docs/static/tooling-protocol/$2
  mkdir -p "$target"
  cp "$1"/*.json "$target"/
  python3 scripts/bundle-tooling-protocol.py "$1" "$target/tooling-protocol.json"
}
publish_tooling_protocol tooling-protocol early-access
for tag in $(git tag --sort=-creatordate | grep -v 'early-access'); do
  if git cat-file -e "$tag:tooling-protocol" 2>/dev/null; then
    tmp=$(mktemp -d)
    git archive "$tag" tooling-protocol | tar -x -C "$tmp"
    publish_tooling_protocol "$tmp/tooling-protocol" "$tag"
    rm -rf "$tmp"
  fi
done

flatmark build -i docs
