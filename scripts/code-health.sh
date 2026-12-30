#!/bin/bash
set -euo pipefail

# Analyzes the server's dependency graph with Codeps (https://github.com/sake92/codeps), adds a snapshot to
# .codeps/server.ndjson and generates the page published at https://sake92.github.io/deder/code-health/
# The docs workflow runs it for every docs deploy (docs changes on main, releases), but doesn't commit the snapshot.
# To keep one in the history, run it on a clean checkout of main, so that it has the hash of a commit that stays, and
# commit .codeps/server.ndjson.
# Arguments are passed to `codeps status`.

CODEPS_VERSION=0.6.0
CODEPS_JAR=tmp/codeps-cli-${CODEPS_VERSION}.jar

if [[ ! -f "$CODEPS_JAR" ]]; then
    mkdir -p tmp
    curl -fsSL "https://github.com/sake92/codeps/releases/download/v${CODEPS_VERSION}/codeps-cli-${CODEPS_VERSION}.jar" -o "$CODEPS_JAR.part"
    mv "$CODEPS_JAR.part" "$CODEPS_JAR"
fi

# Deder generates no SemanticDB when CI is set. Its server reads this when it starts.
unset CI

# From scratch, because SemanticDB files of deleted sources would be analyzed too
deder clean -m server -t compile
deder exec -t compile -m server --log-level warning

java -jar "$CODEPS_JAR" status --project server --out docs/static/code-health/index.html "$@"
