#!/bin/bash
# Imports a real open source project, then compiles and tests it, with the JARs built by ./scripts/build-jars.sh.
# The projects are listed in real-projects.yaml. The generated deder.pkl is used unedited, except for the `tweaks` there.
set -euo pipefail

deder_repo=$(cd "$(dirname "$0")/.." && pwd)
# Ruby is on macOS and on GitHub runners, and it can read YAML
projects=$(ruby -ryaml -rjson -e 'puts JSON.generate(YAML.load_file(ARGV[0]))' "$deder_repo/scripts/real-projects.yaml")
update_build=false
if [[ "${1:-}" == --update-build ]]; then update_build=true; shift; fi
project="${1:-}"
if ! config=$(jq -e --arg p "$project" '.[$p]' <<< "$projects"); then
    echo "Usage: $0 [--update-build] <project>, one of: $(jq -r 'keys | join(", ")' <<< "$projects")" >&2
    exit 2
fi
get() { jq -r "$1" <<< "$config"; }

repo=$(get .repo)
commit=$(get .commit)
min_tests=$(get .minTests)
selectors=()
while IFS= read -r module; do selectors+=(-m "$module"); done < <(get '.testModules // {"%": ""} | keys[]')
while IFS= read -r module; do selectors+=(-m "~$module"); done < <(get '.excludeModules // {} | keys[]')
selectors+=(--log-level warning)
suites=(%)
while IFS= read -r suite; do suites+=("~$suite"); done < <(get '.excludeSuites // {} | keys[]')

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
# builds can add the current time to their version when there are untracked files, like those added below
echo '*' >> .git/info/exclude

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
# Some builds have other options in CI (Pekko, Cats Effect), or use the number of CPUs in them (Cats Effect), but the
# stored build should be the one that users get, and the same on every machine.
# The server runs the original build tool, and this command starts it. Later ones start it again, with CI.
(
    unset CI GITHUB_ACTIONS
    export SBT_OPTS="${SBT_OPTS:-} -XX:ActiveProcessorCount=4"
    deder import
)

# the build as it was imported, before the tweaks
stored_build="$deder_repo/examples/real-world/$project/deder.pkl"
jq -nrj --argjson names "$(get '.linuxNames // {}')" --rawfile build deder.pkl '
  reduce ($names | to_entries[]) as $n ($build; split($n.key) | join($n.value))' > "$work_dir/imported.pkl"
if [[ "$update_build" == true ]]; then
    mkdir -p "$(dirname "$stored_build")"
    cp "$work_dir/imported.pkl" "$stored_build"
    echo "=== Stored the imported build in $stored_build"
    exit 0
fi
build_changed=false
if ! diff -u "$stored_build" "$work_dir/imported.pkl" > "$work_dir/build.diff"; then build_changed=true; fi

tweaks_count=$(get '.tweaks // [] | length')
for ((i = 0; i < tweaks_count; i++)); do
    tweak=$(get ".tweaks[$i]")
    file=$(jq -r .file <<< "$tweak")
    echo "=== Tweak $file: $(jq -r .why <<< "$tweak")"
    # fails when the text to replace isn't there exactly once
    jq -nrj --argjson tweak "$tweak" --rawfile content "$file" '
      if $tweak.append then $content + $tweak.append + "\n"
      else ($content | split($tweak.replace)) as $parts
        | if ($parts | length) == 2 then $parts | join($tweak.with)
          else error("found \(($parts | length) - 1) times, expected once: \($tweak.replace)") end
      end' > "$work_dir/tweaked"
    cp "$work_dir/tweaked" "$file"
done
# the server reads its properties when it starts, and the import can add JAVA_OPTS
deder shutdown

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

if [[ "$build_changed" == true ]]; then
    head -200 "$work_dir/build.diff"
    echo "The import makes a different build than the stored one. If that's intended, run: $0 --update-build $project" >&2
    exit 1
fi
