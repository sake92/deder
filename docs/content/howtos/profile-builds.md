---
layout: howto.html
title: Profile a build
---

# Profile a build

The Deder server records its work as [OTEL](/howtos/otel.html) traces. The standard OTEL Java agent can write them to a file,
so you (or an AI agent) can see what makes a build slow without running a collector or a UI.

## Record a trace

Run this in the root of the project, on macOS or Linux:

```shell
mkdir -p .deder/profile
curl -fL -o .deder/profile/otel.jar https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.34.0/opentelemetry-javaagent.jar

cat > .deder/profile/otel.yaml <<EOF
file_format: "1.0"
tracer_provider:
  processors:
    - batch:
        schedule_delay: 500
        exporter:
          otlp_file/development:
            output_stream: file://$PWD/.deder/profile/traces.jsonl
EOF
```

Add the agent to `JAVA_OPTS` in `.deder/server.properties`, after any options that are already there:

```properties
JAVA_OPTS=-javaagent:.deder/profile/otel.jar -Dotel.config.file=.deder/profile/otel.yaml
```

Restart the server and run the slow command:

```shell
deder shutdown && sleep 1
deder exec -t compile
```

The first command after a restart is slower, because the server's JVM is cold.
To measure everyday builds, run the command once, change a source file, and run it again.

The file exporter is still in development (hence its name), so use this version of the agent, or check its docs when you change it.

## Read it

This [jq](https://jqlang.org) script shows the last command: its slowest tasks, and the chain of dependent tasks that took the longest.
It needs a Deder server newer than 0.28.0.

```shell
cat > .deder/profile/summary.jq <<'EOF'
[inputs.resourceSpans[].scopeSpans[] | select(.scope.name == "deder-server").spans[]
  | (.attributes // [] | map({key, value: .value}) | from_entries) as $attrs
  | {name, id: .spanId, parent: .parentSpanId,
     start: (.startTimeUnixNano | tonumber / 1e9), end: (.endTimeUnixNano | tonumber / 1e9),
     isTask: ($attrs | has("task.dependsOn")),
     dependsOn: [$attrs["task.dependsOn"].arrayValue.values[]?.stringValue],
     cached: ($attrs["task.fromCache"].boolValue // false)}
  | .seconds = ((.end - .start) * 100 | round / 100)] as $spans
| ($spans | map(select(.isTask)) | max_by(.end).parent) as $request
| ($spans | map(select(.isTask and .parent == $request))) as $tasks
| ($tasks | INDEX(.name)) as $byName
| ($spans[] | select(.id == $request) | "\(.name): \(.seconds)s, \($tasks | length) tasks, \($tasks | map(select(.cached)) | length) from cache"),
  "Slowest tasks:",
  ($tasks | sort_by(-.seconds)[:10][] | "  \(.seconds)s \(.name)"),
  "Longest chain:",
  ([$tasks | max_by(.end) | recurse([.dependsOn[] | $byName[.] // empty] | max_by(.end) // empty)]
    | reverse[] | select(.seconds >= 0.05) | "  \(.seconds)s \(.name)")
EOF

jq -nr -f .deder/profile/summary.jq .deder/profile/traces.jsonl
```

```
cli.exec.compile: 4.47s, 1108 tasks, 206 from cache
Slowest tasks:
  2.17s hardwood-core.compile
  1.32s hardwood-parquet-testing-runner-test.dependencyJars
  0.91s hardwood-s3-test.dependencyJars
  ...
Longest chain:
  0.83s hardwood-error-prone-checks.dependencyJars
  0.05s hardwood-error-prone-checks.compileClasspath
  0.05s hardwood-error-prone-checks.runClasspath
  0.08s hardwood-core.javacAnnotationProcessorModules
  2.17s hardwood-core.compile
  0.68s hardwood-core-test.compile
  0.08s hardwood-fuzz-test.compile
```

- **The longest chain** is what decides how long the build takes. Tasks outside of it ran at the same time as the chain,
  so making them faster doesn't help. To shorten it, make its tasks faster, or remove a dependency between them.
- **From cache** never counts all tasks: many only read the config and always run. If a slow task like `compile` runs again
  when nothing changed, see [Caching](/reference/caching.html).

`traces.jsonl` has one JSON object per line (OTLP), with all spans and their attributes. Spans inside a task show its steps,
e.g. `ZincCompiler.incrementalCompile` or `DependencyResolver.fetchFiles`.

## Stop recording

Remove the options from `JAVA_OPTS`, delete `.deder/profile`, and run `deder shutdown`.
