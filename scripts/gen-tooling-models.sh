#!/bin/bash
# Generate the Deder Tooling Protocol models (tooling-client module) from the protocol's JSON Schemas.
#
# Usage: ./scripts/gen-tooling-models.sh [schema-url]
#
# The default URL is the protocol of the latest Deder build (early-access);
# pass e.g. https://sake92.github.io/deder/tooling-protocol/v1.0.0/tooling-protocol.json to pin a release.
# Regenerating keeps manual edits (openapi4s merges into existing files), e.g. the `@fallback` cases.

set -euo pipefail

SCHEMA_URL="${1:-https://sake92.github.io/deder/tooling-protocol/early-access/tooling-protocol.json}"
OPENAPI4S_VERSION="0.10.1-SNAPSHOT"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"

scala-cli run --server=false --scala 2.13 \
  --repository m2Local \
  --repository https://central.sonatype.com/repository/maven-snapshots/ \
  --dep "ba.sake:openapi4s-cli_2.13:$OPENAPI4S_VERSION" \
  --main-class ba.sake.openapi4s.cli.OpenApi4sMain \
  -- \
  --url "$SCHEMA_URL" \
  --base-folder "$ROOT_DIR/tooling-client/src" \
  --base-package ba.sake.deder.tooling.protocol \
  --models tupson
