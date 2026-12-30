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

# The unversioned plugin API schema, imported by plugins of Deder 0.27 and older: from the last tag that has it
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

# The config reference: Pkldoc of the last release's schemas, linked from docs/content/reference/config.md.
# From the files, not from the published package: its metadata is only online once this site is deployed.
# DederInternals.pkl is left out, users don't need it.
if command -v pkldoc >/dev/null; then
  version=$(git tag --sort=-creatordate | awk '/^v[0-9]+\.[0-9]+\.[0-9]+$/ && !found { print substr($0, 2); found = 1 }')
  # pkldoc looks for doc-package-info.pkl in the directory of the schemas
  schemas=$(mktemp -d)
  cp docs/static/config/v$version/Deder*.pkl "$schemas"
  cat > "$schemas/doc-package-info.pkl" <<EOF
/// Everything you can set in \`deder.pkl\`, the Deder build file. Start with the \`DederProject\` module.
amends "pkl:DocPackageInfo"

name = "ba.sake.deder.config"
version = "$version"
importUri = "package://sake92.github.io/deder/pkl/config@$version#/"
authors {}
sourceCode = "https://github.com/sake92/deder/tree/v$version/$CONFIG_DIR/"
issueTracker = "https://github.com/sake92/deder/issues"
EOF
  rm -rf docs/static/config-docs
  pkldoc --no-project --no-symlinks -o docs/static/config-docs \
    "$schemas"/doc-package-info.pkl "$schemas"/Deder{Project,Plugins,Credentials,Tpolecat,Typelevel}.pkl > /dev/null
else
  echo "WARNING: pkldoc is not installed, the config reference is missing from the docs"
fi

flatmark build -i docs
