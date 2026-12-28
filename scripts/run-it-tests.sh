#!/bin/bash
set -euo pipefail

export DEDER_PLUGIN_API_VERSION="it-test-version"
export VERSION="$DEDER_PLUGIN_API_VERSION"

# Clean up any lingering server artifacts in sample projects
find integration/test/resources/sample-projects -name ".deder" -type d -exec rm -rf {} + 2>/dev/null || true

# tests run in tmp/
rm -rf ./tmp
# A restored CI output cache can contain reports from an older or fuller run.
# Remove only integration reports so a local invocation does not erase unit reports.
find .deder/out/integration-test .deder/out/bsp-integration-test \
    -type f -path '*/reports/junit/TEST-*.xml' -delete 2>/dev/null || true
# Shared local Maven repository for integration tests.
# Plugin artifacts are published here and consumers resolve from here.
mkdir -p tmp/m2
export DEDER_TMP_M2_REPO=$(realpath tmp/m2)

# CI builds the JARs once and restores .deder/out in each integration job
if [[ "${DEDER_IT_SKIP_BUILD:-false}" != "true" ]]; then
    ./scripts/build-jars.sh
fi
export DEDER_CLIENT_PATH=$(realpath .deder/out/client/assembly/out.jar)
export DEDER_SERVER_PATH=$(realpath .deder/out/server/assembly/out.jar)
export DEDER_TEST_RUNNER_PATH=$(realpath .deder/out/test-runner/assembly/out.jar)

# This build itself runs on the released server: its released plugins may not work with this branch's plugin API.
# The tests use this branch's JARs, from the variables above.
# Restart the server, because deder.pkl reads those variables from its environment.
deder shutdown && sleep 1

# Publish plugin-api + config with a fixed version so the hello-plugin integration test can resolve them
# (publishes to DEDER_TMP_M2_REPO when set, otherwise to ~/.m2)
deder exec -t publishLocal -m config -m plugin-api

# Forward suite selectors and framework arguments unchanged to the test modules (both by default).
module_args=()
for module in ${DEDER_IT_MODULES:-integration-test bsp-integration-test}; do
    module_args+=(-m "$module")
done
deder exec -t test "${module_args[@]}" "$@"
