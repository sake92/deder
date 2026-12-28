---
title: Deder Tooling Protocol
description: Design of the Deder Tooling Protocol, the server API for dashboards, scripts and agents
---

# {{ page.title }}

> Available since Deder 0.25. See [Compatibility](#compatibility) for what can change between versions.

The Deder Tooling Protocol (DTP) lets tools see and control **everything the Deder server is doing**: every request in
flight, whether it came from a CLI, an IDE (BSP) or another tool, their progress and output, task statistics, caches and
plugins. Its clients are the TUI and web dashboards, scripts, and AI agents.

It sits next to the two existing protocols, and replaces neither:

| Protocol | Socket | Purpose |
|---|---|---|
| CLI protocol | `.deder/server-cli.sock` | private to the `deder` client: one client, its own request |
| BSP | `.deder/server-bsp.sock` | standard IDE protocol |
| **Tooling Protocol** | `.deder/server-tooling.sock` | public: the whole server, for tools |

## Goals

- **Insight into everything**: all requests, from any caller, not only the ones the tool started.
- **Simple to use from anywhere**: newline-delimited JSON, usable with `nc -U` and `jq`, or through `deder api` from any
  language.
- **Stable**: tools built against one Deder version keep working with newer ones (see [Compatibility](#compatibility)).
- **No server-side state per client**: request/response only. Clients poll, as the dashboards do today.

Non-goals for now: server push, subscriptions, a published client library, replacing the CLI protocol or BSP.

## Transport

- A Unix domain socket at `.deder/server-tooling.sock`, opened by the server next to the CLI and BSP sockets.
  Access control is the socket file's permissions, like the other sockets: only the user running the server can connect.
- **Framing**: UTF-8, one JSON message per line, terminated by `\n`. JSON escapes newlines inside strings, so a message
  never spans lines.
- A connection carries any number of requests. A client may send several requests without waiting; responses can arrive
  in any order and are matched by `id`.
- A client may stop sending (half-close its side, as `nc` and `deder api` do when their input ends): the server still
  answers every request it has received, then closes the connection.
- **`deder api`** connects to the socket and pipes stdin/stdout to it, so any language or agent can use the protocol
  without Unix socket support.

## Messages: JSON-RPC 2.0

Every message is a [JSON-RPC 2.0](https://www.jsonrpc.org/specification) object, or a batch: an array of them, answered
with one array of responses.

```json
{"jsonrpc":"2.0","id":1,"method":"requests/list","params":{}}
{"jsonrpc":"2.0","id":1,"result":[...]}
{"jsonrpc":"2.0","id":2,"error":{"code":-32601,"message":"Method not found: requests/lst"}}
```

`params` is always an object, and may be omitted when a method has no required parameters.
`id` is a string or an integer, and the response carries it back unchanged. A request without an `id` is a
notification and gets no response. Other kinds of `id` (an object, an array, a boolean) make an invalid request;
`null` and fractions are allowed by JSON-RPC but discouraged, so don't use them.

### Errors

| Code | Meaning |
|---|---|
| -32700 | Parse error: the line is not valid JSON |
| -32600 | Invalid request: not a JSON-RPC 2.0 request object |
| -32601 | Method not found |
| -32602 | Invalid params |
| -32603 | Internal error |
| -32800 | Call cancelled: the client sent `$/cancelRequest` with its `id`, as in LSP. This stops the call, not a build: use [`requests/cancel`](#requestscancel) for that |
| -32000 | Project not loaded: `deder.pkl` is invalid (`data.configError` has the message) |
| -32001 | Not found: unknown request id, module or task (`data.kind` says which) |

## Compatibility

The protocol is versioned by `protocolVersion` in [`server/info`](#serverinfo), e.g. `"1.0"`. Within a major version:

- the server only **adds**: new methods, new optional fields in results, new optional params, new values in
  string-valued fields (e.g. a new `caller` or output entry `kind`);
- nothing is removed or renamed, and a field's type never changes.

So that this works in both directions:

- **clients ignore** fields, values and output entry kinds they do not know, and treat a missing optional field and
  `null` the same;
- the server ignores unknown params, and treats a missing optional param as its default.

Enumerations are plain strings, never a closed set a client must match exhaustively. The wire types are written for the
protocol, not reused from server internals (e.g. compile diagnostics have their own shape, not zinc's `xsbti.Problem`),
so the server can change internally without changing the protocol.

There is no handshake: a client that cares about versions calls `server/info` first.

The server writes **every field**, `null` when it has no value. Arrays and maps are never `null`: they are empty
instead.

## OpenRPC document

An [OpenRPC](https://open-rpc.org/) document defines the protocol: every method with its params, result and errors, and
the [JSON Schemas](https://json-schema.org/) of all types under `components.schemas`. The server's methods and wire types
are tested against it.

- `https://sake92.github.io/deder/tooling-protocol/early-access/openrpc.json` (latest, from `main`)
- `https://sake92.github.io/deder/tooling-protocol/<version>/openrpc.json` (a release, e.g. `v0.25.0`)

Every property is required, so a generated model has all fields; optional ones are nullable. Generate a client from
it, e.g. a Scala one with [OpenAPI4s](https://sake92.github.io/openapi4s/howtos/jsonrpc-ekser.html) (models, plus an
[Ekser](https://github.com/sake92/ekser) client and server). Enumerations and output entry kinds are open: give them a
fallback for values a newer server adds.

## Methods

Times are ISO-8601 strings in UTC, durations are milliseconds.

### `server/info`

```json
// result
{
  "serverVersion": "1.0.0",
  "protocolVersion": "1.0",
  "projectRoot": "/home/me/myproject",
  "pid": 12345,
  "startTime": "2027-01-10T09:00:00Z",
  "uptimeMillis": 3600000,
  "requestsServed": 120,
  "requestErrors": 3,
  "projectLoaded": true,
  "configError": null,
  "jvm": {
    "javaVersion": "21.0.5", "javaVendor": "Eclipse Adoptium",
    "osName": "Linux", "osArch": "amd64", "processors": 16,
    "heapUsedBytes": 512000000, "heapMaxBytes": 4294967296
  }
}
```

Always works, also when `deder.pkl` is invalid (`projectLoaded: false`, `configError` set).

### `modules/list`

```json
// result
[{"id": "common", "type": "scala", "root": "common", "moduleDeps": [],
  "scalaVersion": "3.9.0", "scalaJsVersion": null, "scalaNativeVersion": null},
 {"id": "app", "type": "scala-js", "root": "app", "moduleDeps": ["common"],
  "scalaVersion": "3.9.0", "scalaJsVersion": "1.22.0", "scalaNativeVersion": null}]
```

### `tasks/list`

```json
// params (optional): only the tasks available for this module
{"moduleId": "app"}
// result
[{"name": "compile", "description": "Compiles the module", "category": "build", "kind": "standard",
  "supportedModuleTypes": ["java", "scala"], "singleton": false, "plugin": null}]
```

Without `moduleId`, all public tasks. `kind` is `standard`, `sourceGenerator` or `resourceGenerator`.
`supportedModuleTypes` empty means all module types. `plugin` is the id of the plugin that added the task, or null
for built-in tasks.

### `tasks/plan`

```json
// params
{"task": "compile", "moduleIds": ["app"]}
// result: a task instance depends only on ones in earlier stages, and starts as soon as those it depends on are done
{"stages": [["common.compile"], ["app.compile"]]}
```

`moduleIds` are module selectors like `deder exec -m` takes (`%` wildcards, `~` exclusions); empty or missing means
all modules that have the task.

### `tasks/run`

Starts a task and returns immediately. Follow it with `requests/get` and `requests/output`.

```json
// params
{"task": "test", "moduleIds": ["app-test"], "args": []}
// result
{"requestId": "r-42"}
```

`moduleIds` work as in `tasks/plan`. An unknown task or module is rejected with `-32602` before anything starts.
Watch mode is not available over DTP yet.

Tasks that run a process in the client (e.g. `run`) add a [`RunSubprocess`](#output-entries) entry to the output, as
for every other caller. The client decides what to do with it: run it, show the command, or ignore it.

### `requests/list`

The requests in flight, from every caller.

```json
// result
[{
  "requestId": "r-41",
  "caller": "cli",
  "task": "compile",
  "moduleIds": ["app"],
  "startTime": "2027-01-10T09:59:58Z",
  "state": "EXECUTING",
  "lockProgress": null,
  "stageProgress": {
    "currentStage": 1, "totalStages": 2,
    "completed": ["common.compile"], "failed": [], "skipped": [],
    "running": ["app.compile"], "pending": []
  }
}]
```

- `caller`: `cli`, `bsp`, `tooling`, ... (string, may get new values).
- `state`: `QUEUED`, `ACQUIRING_LOCKS`, `EXECUTING`, `COMPLETED`.
- `lockProgress` (while `ACQUIRING_LOCKS`):
  `{"acquired": 1, "total": 3, "blockingOn": "common.compile", "heldBy": "r-40"}`.
- `stageProgress` (while `EXECUTING`): `currentStage` is the number of finished tasks (completed, failed or skipped) and
  `totalStages` the number of all tasks. The names are from older servers, which ran tasks in stages.
  `pending` are all tasks that have not started yet.

### `requests/get`

```json
// params
{"requestId": "r-41"}
// result: the request as in requests/list, plus `finished` once it is done
{"requestId": "r-41", "state": "COMPLETED", ...,
 "finished": {
   "durationMillis": 5300, "success": false, "cancelled": false, "error": "compilation failed with 2 errors",
   "outcomes": [{"moduleId": "common", "success": true, "error": null, "fromCache": true, "durationMillis": 3},
                {"moduleId": "app", "success": false, "error": "compilation failed with 2 errors", "fromCache": false, "durationMillis": 2140}],
   "summary": "..."
 }}
```

`outcomes` has one entry per module the task ran for. Its `durationMillis` is how long that module's task took, without
the tasks it depends on (e.g. `app.compile`, not `app.compileClasspath`); `null` when the task did not run, e.g. it was
skipped. `summary` is the plain-text summary the CLI prints at the end of
a run. Both are set when the server has them, otherwise missing. `cancelled` is `true` when the request was cancelled
(Ctrl-C or [`requests/cancel`](#requestscancel)) rather than failing; `success` is `false` then. Older servers
leave it out: treat a missing value as `false`.

### `requests/history`

```json
// params (optional)
{"limit": 50}
// result: finished requests, newest first, same shape as requests/get
```

### `requests/output`

Output and events of a request, by position, so polling picks up where it left off.

```json
// params
{"requestId": "r-41", "from": 0}
// result
{
  "entries": [
    {"kind": "Log", "seq": 0, "time": "2027-01-10T09:59:58Z", "level": "INFO", "moduleId": "app", "message": "Compiling 3 files"},
    {"kind": "CompileDiagnostic", "seq": 1, "time": "2027-01-10T10:00:01Z", "moduleId": "app", "severity": "ERROR",
     "path": "app/src/Main.scala", "line": 10, "column": 3, "message": "Not found: foo"},
    {"kind": "CompileFinished", "seq": 2, "time": "2027-01-10T10:00:03Z", "moduleId": "app", "errors": 1, "warnings": 0}
  ],
  "next": 3,
  "finished": true,
  "truncated": false
}
```

- Ask again with `from: next` to get only new entries.
- `truncated: true`: entries before the oldest returned one were dropped (see [Retention](#output-retention)).
- `finished: true`: the request is done and no more entries will come.

#### Output entries

Every entry has `seq`, `time` and `kind`, the name of its schema. Clients skip kinds they do not know.

| `kind` | Fields |
|---|---|
| `Output` | `text`: plain output, e.g. what `deder exec` prints |
| `Log` | `level` (`ERROR`, `WARNING`, `INFO`, `DEBUG`, `TRACE`), `moduleId?`, `message` |
| `TaskProgress` | `moduleId`, `task`, `progress`, `total` |
| `CompileStarted` | `moduleId`, `files` |
| `CompileDiagnostic` | `moduleId`, `severity`, `path?`, `line?`, `column?`, `message` |
| `CompileFinished` | `moduleId`, `errors`, `warnings` |
| `RunSubprocess` | `command`, `env`, `watch`: the task asks its caller to run this process |
| `RequestFinished` | `success`: the last entry of a CLI request |

Logs of every level are kept, including `DEBUG`: filter by `level` in the client.

### `requests/cancel`

```json
// params
{"requestId": "r-41"}
// result
{"cancelled": true}
```

### `stats/tasks`

```json
// result: per task name
[{"task": "compile", "executions": 40, "cacheHits": 31, "errors": 2, "lastError": null,
  "durationMillis": {"min": 120, "max": 9100, "mean": 1400, "p50": 900, "p95": 6000, "p99": 8800}}]
```

### `caches/list` and `caches/purge`

```json
// caches/list result: in-memory caches of the server
[{"name": "dependencyResolution", "estimatedSize": 52, "hits": 1200, "misses": 60, "hitRate": 0.95, "evictions": 0}]
// caches/purge result
{"cachesCleared": 4, "historyEntriesRemoved": 20}
```

### `plugins/list`

```json
// result
[{"id": "protobuf", "loaded": true, "error": null, "tasks": ["protobufGenerate", "protobufSourceFiles"]}]
```

## Output retention

The server keeps the output of requests in memory, so `requests/output` works for requests started by any caller,
including a `deder exec` running in a terminal:

- output of requests in flight is always kept, up to the per-request limit;
- of finished requests, only the most recent ones keep their output.

Both limits are [server properties](/reference/server-properties.html):

| Property | Default | Meaning |
|---|---|---|
| `toolingOutputRequests` | `10` | finished requests whose output is kept |
| `toolingOutputMaxEntries` | `5000` | entries kept per request; older ones are dropped (`truncated`) |

Long-running watch requests keep only their latest entries. For complete traces, use
[OpenTelemetry](/howtos/otel.html).

TODO: persist each task's log under `.deder/out/<module>/<task>/`, so the output of past runs survives the in-memory
limits and server restarts.

## Clients

- **`deder api`**: stdio bridge to the socket, for scripts and agents. Example:
  `echo '{"jsonrpc":"2.0","id":1,"method":"requests/list"}' | deder api`.
- **TUI** (`deder tool tui`): connects to the socket directly. It no longer needs the web dashboard.
- **Web dashboard** (`deder tool webui`): a tool, not a plugin. It connects to the socket and serves the HTML/HTTP UI to
  the browser, so the server needs no HTTP stack and opens no port.

## Coverage of the current dashboards

Everything the web dashboard and the TUI do today maps onto DTP:

| Dashboard feature (current HTTP API) | DTP |
|---|---|
| Modules table and dependency graph (`/api/modules`) | `modules/list` |
| Task list (`/api/tasks`) | `tasks/list` |
| Run a task and show its log (`/api/tasks/exec`, `.../logs`) | `tasks/run`, `requests/get`, `requests/output` |
| Cancel (`/api/cancel`, `/api/tasks/cancel`) | `requests/cancel` |
| Live requests with lock and stage progress (`/api/stats/request-statuses`) | `requests/list` |
| History with filter, sort and paging (`/api/stats/history`) | `requests/history`, filtered by the client |
| Task and module aggregates, module breakdown, error summary | computed by the client from `requests/history`, as today |
| Overview and server card (`/api/stats/overview`, `/api/server`) | `server/info` |
| Cache stats and purge, plugins | `caches/list`, `caches/purge`, `plugins/list` |
| List of runs the dashboard started | client-side state |

## Implementation notes

- `tooling-protocol/openrpc.json` defines the protocol. [OpenAPI4s](https://sake92.github.io/openapi4s/howtos/jsonrpc-ekser.html)
  generates the models, the client (`ToolingClient`, in `deder-tooling-client`) and the server routes from it;
  `ToolingSchemaSuite` checks that the document is consistent and the generated routes are in step with it.
- A `ToolingSocketServer` next to the CLI and BSP servers, with its own socket. JSON-RPC (framing, ids, batches,
  notifications, cancellation, params decoding, standard errors) is [Ekser](https://github.com/sake92/ekser)'s.
- `ToolingHandlers` maps `DederProjectInternals`, the task registry and the project state to the generated models.
  Changing internals must not change them.
- An output buffer per request, fed from the same notifications the CLI and BSP clients receive, bounded by the
  retention properties.
- Requests started over DTP get the caller `tooling`.
- Each method gets a unit test for its JSON shape, and an integration test drives the socket the way `deder api` does.

## Later

- Test results per suite and test case (today visible through `Log` and `Output` entries).
- Server push (JSON-RPC notifications) for clients that do not want to poll; additive, as JSON-RPC defines
  notifications.
- Persisted task logs (see the TODO above).
