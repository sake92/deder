---
layout: reference.html
title: Server Properties File
---

# Server Properties File

You can use `.deder/server.properties` to specify server properties when the client starts it.
Example:
```properties
localPath=myprojects/deder/.deder/out/server/assembly/out.jar
testRunnerLocalPath=myprojects/deder/.deder/out/test-runner/assembly/out.jar
logLevel=debug
logRolloverPattern=%d{yyyy-MM-dd-HH}
logMaxHistory=14
logTotalSizeCap=500MB
JAVA_OPTS=-javaagent:otel.jar -Dotel.service.name=my-project -Dotel.exporter.otlp.protocol=grpc -Dotel.exporter.otlp.endpoint=http://localhost:4317
```


If you make changes to it, make sure you restart the server manually:
```shell
deder shutdown
deder version
```

A change of the server version (`version` here, or the Deder config version in `PklProject`) doesn't need that: the next CLI command
restarts the server with the new version. If another command (e.g. `--watch`) or an IDE build is using the server, or the
new version can't be downloaded, the command prints a warning and uses the old server.
IDE (BSP) and `deder api` connections never restart the server themselves.

Run [`deder doctor`](/reference/doctor.html) to validate this file: it flags unknown (e.g. misspelled) properties and values the server would reject, without starting the server.

Available properties:
- `version` - server version to download and run, e.g. `v0.24.0` or `early-access`. Overrides the version of the Deder config package in [PklProject](/reference/pkl-project.html). It doesn't have to match the client version.
- `logLevel` - log level used for server log at `.deder/logs/server.log`, one of `ERROR`, `WARN`, `INFO`, `DEBUG`, `TRACE`. Defaults to `INFO`
- `maxInactiveSeconds` - max number of seconds server is inactive before it shuts down automatically
- `JAVA_OPTS` - java options passed to server java process
- `maxConnectSeconds` - max number of seconds the client waits for the server to start before giving up. Defaults to `30`. Increase this on slow machines or CI environments.
- `localPath` - fixed local path to server JAR, useful for developing Deder and debugging. **Note:** When using localPath, the global cache is bypassed - the artifact is copied directly without caching. This ensures you're always testing your latest local build.
- `testRunnerLocalPath` - fixed local path to test-runner JAR, useful for developing Deder and debugging. **Note:** When using testRunnerLocalPath, the global cache is bypassed - the artifact is copied directly without caching.
- `watchDebounceMillis` - in watch mode, how many milliseconds of quiet to wait after the last file change before re-executing tasks. Several quick changes (e.g. a save that touches many files) then trigger a single run. Defaults to `300`.
- `forkTestFlushIntervalMs` - interval in milliseconds for flushing partial test output from forked test JVMs. Setting to `0` disables periodic flushing (output only appears when each test suite completes). Defaults to `1000` (1 second).
- `compileProgressIntervalMs` - minimum interval in milliseconds between compile-progress lines shown by CLI clients. The limit is global across concurrent compilations. Setting to `0` disables dedicated compile progress output. Defaults to `500`.
- `taskLockTimeoutSeconds` - maximum number of seconds to wait when acquiring a task lock before giving up. If another request is holding the lock (e.g., a long-running compilation), the waiting request will fail with a timeout error instead of blocking indefinitely. Must be greater than `0`. Defaults to `600` (10 minutes).
- `cancelGracePeriodMs` - milliseconds to wait after setting the cancellation token before forcefully interrupting task threads. Cooperative tasks (like Zinc compilation) have this window to stop themselves cleanly. Set to `0` to disable forceful interruption (cooperative cancellation only). Defaults to `1500` (1.5 seconds).
- `logRolloverPattern` - Logback date pattern for rolled log file naming (see [Logback docs](https://logback.qos.ch/manual/appenders.html#TimeBasedRollingPolicy)). Controls rollover frequency: `%d{yyyy-MM-dd-HH}` = hourly (default), `%d{yyyy-MM-dd}` = daily, `%d{yyyy-MM-dd_HH-mm}` = per-minute, etc. Defaults to `%d{yyyy-MM-dd-HH}`. The pattern is always placed under `.deder/logs/`. A plain date pattern is wrapped into a file name, e.g. `%d{yyyy-MM-dd-HH}` gives `.deder/logs/server.2026-12-01-16.log`; a pattern that already ends in `.log`, `.gz` or `.zip` (e.g. `server-%d{yyyy-MM-dd}.log.gz`, which also compresses) is used as is.
- `logMaxHistory` - maximum number of days to retain rolled log files. Defaults to `7`.
- `logTotalSizeCap` - maximum total size of all archived log files. Supports `KB`, `MB`, `GB` suffixes. Defaults to `1GB`.
- `pklHttpRewrites` - rewrites the URLs Pkl downloads packages from, as comma-separated `from=to` URL prefixes, e.g. `https://sake92.github.io/=https://mirror.example.com/pages/,https://github.com/=https://mirror.example.com/github/` for a mirror. See [PklProject](/reference/pkl-project.html).
- `toolingOutputRequests` - how many finished requests keep their output in memory for the [Tooling Protocol](/reference/tooling-protocol.html) (`requests/output`). Requests in flight always keep theirs. Defaults to `10`.
- `toolingOutputMaxEntries` - output entries kept per request for the Tooling Protocol; older ones are dropped. Defaults to `5000`.
