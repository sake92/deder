#!/bin/bash
# Imports a real open source project, then compiles and tests it, with the JARs built by ./scripts/build-jars.sh.
# The generated deder.pkl is used unedited: when a project needs an edit, that's an import bug to fix.
set -euo pipefail

deder_repo=$(cd "$(dirname "$0")/.." && pwd)
projects="$deder_repo/scripts/real-projects.json"
project="${1:-}"
if ! config=$(jq -e --arg p "$project" '.[$p]' "$projects"); then
    echo "Usage: $0 <project>, one of: $(jq -r 'keys | join(", ")' "$projects")" >&2
    exit 2
fi
get() { jq -r "$1" <<< "$config"; }

repo=$(get .repo)
commit=$(get .commit)
min_tests=$(get .minTests)
selectors=(-m %)
while IFS= read -r module; do selectors+=(-m "~$module"); done < <(get '.excludeModules // {} | keys[]')
selectors+=(--log-level warning)
suites=(%)
while IFS= read -r suite; do suites+=("~$suite"); done < <(get '.excludeSuites // {} | keys[]')
if [[ $(get 'has("unsetCI")') == true ]]; then unset CI; fi

out="$deder_repo/.deder/out"
client="$out/client/assembly/out.jar"

# not in the repo's tmp/: the paths of Unix sockets must be short
work_dir=$(mktemp -d /tmp/deder-real-XXXXXX)
project_dir="$work_dir/$project"
echo "Testing $repo@$commit in $project_dir"

# Start with an empty cache, like a new user
export COURSIER_CACHE="$work_dir/coursier"
export NO_COLOR=1

git init -q "$project_dir"
cd "$project_dir"
git fetch -q --depth 1 "https://github.com/$repo.git" "$commit"
git checkout -q FETCH_HEAD

mkdir .deder
cat > .deder/server.properties <<EOF
localPath=$out/server/assembly/out.jar
testRunnerLocalPath=$out/test-runner/assembly/out.jar
maxConnectSeconds=120
EOF
# The import keeps an existing PklProject. The one it creates needs a published config package, which this build has none.
cat > PklProject <<EOF
amends "pkl:Project"
dependencies {
  ["deder"] = import("$deder_repo/config/resources/ba/sake/deder/config/PklProject")
}
EOF

deder() { java -jar "$client" "$@"; }
trap 'deder shutdown > /dev/null 2>&1 || true' EXIT

echo "=== Import"
deder import
echo "=== Compile"
deder exec -t compile --log-level warning
echo "=== Test"
if ! deder exec -t test "${selectors[@]}" "${suites[@]}" 2>&1 | tee "$work_dir/test.log"; then
    if [[ $(get 'has("retryFailed")') != true ]]; then exit 1; fi
    echo "=== Retry the failed tests once"
    deder exec -t test "${selectors[@]}" --failed
fi

# A run that finds no tests passes too, so check how many passed
passed=$(sed -nE 's/.*Suites:.*Tests:.* ([0-9]+) passed.*/\1/p' "$work_dir/test.log" | tail -1)
if [[ "${passed:-0}" -lt "$min_tests" ]]; then
    echo "Expected at least $min_tests passing tests, but only ${passed:-0} passed" >&2
    exit 1
fi
echo "=== $project: $passed tests passed (expected at least $min_tests)"
