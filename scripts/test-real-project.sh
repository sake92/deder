#!/bin/bash
# Imports a real open source project, then compiles and tests it, with the JARs built by ./scripts/build-jars.sh.
# The generated deder.pkl is used unedited: when a project needs an edit, that's an import bug to fix.
set -euo pipefail

# Expected: at least this many passing tests, because a run that finds no tests passes too.
# When updating a commit, update the number of tests too.
project="${1:-}"
modules=(-m %)
suites=()
retry_failed=false
case "$project" in
    spring-petclinic)
        repo=spring-projects/spring-petclinic
        commit=3be767b4d6ebde5e331302c546d31a3e6884737c
        min_tests=80
        # they need Docker
        suites=('%' '~%.MySqlIntegrationTests' '~%.PostgresIntegrationTests')
        ;;
    commons-lang)
        repo=apache/commons-lang
        commit=23d95a674c166bd577586fe45af4562ca993bab1
        min_tests=113000 # a few depend on the OS and the JDK
        # nested classes that fail on purpose, run by DefaultLocaleExtensionTest: Surefire leaves nested classes out
        # shellcheck disable=SC2016
        suites=('%' '~%.DefaultLocaleExtensionTest$SetupFailure' '~%.DefaultLocaleExtensionTest$TestFailure')
        ;;
    ox)
        repo=softwaremill/ox
        commit=af5f8f7c10660b05da62276dc6a2bee86d7373a4
        min_tests=1040
        modules=(-m '%-test%' -m '~%-native-%') # the Native tests don't link yet
        retry_failed=true # many tests have limits of a few milliseconds
        # The import uses the tpolecat template, which adds -Werror when CI is set, but Ox's sbt build doesn't.
        # Remove this when the import is fixed.
        unset CI
        ;;
    *)
        echo "Usage: $0 spring-petclinic|commons-lang|ox" >&2
        exit 2
        ;;
esac

deder_repo=$(cd "$(dirname "$0")/.." && pwd)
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
# ${suites[@]+...}: bash 3.2 on macOS treats an empty array as unset
if ! deder exec -t test "${modules[@]}" --log-level warning ${suites[@]+"${suites[@]}"} 2>&1 | tee "$work_dir/test.log"; then
    if [[ "$retry_failed" != "true" ]]; then exit 1; fi
    echo "=== Retry the failed tests once"
    deder exec -t test "${modules[@]}" --log-level warning --failed
fi

passed=$(sed -nE 's/.*Suites:.*Tests:.* ([0-9]+) passed.*/\1/p' "$work_dir/test.log" | tail -1)
if [[ "${passed:-0}" -lt "$min_tests" ]]; then
    echo "Expected at least $min_tests passing tests, but only ${passed:-0} passed" >&2
    exit 1
fi
echo "=== $project: $passed tests passed (expected at least $min_tests)"
