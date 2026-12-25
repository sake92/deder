---
layout: reference.html
title: Doctor
---

# Doctor

`deder doctor` diagnoses common problems with the Deder setup of a project.
Run it from the project root when the server won't start, the IDE won't connect, or something behaves oddly.

```shell
deder doctor
```

It runs in two phases:

1. **Client checks** never need a server, so they still work when the server can't start.
2. **Server checks** run on the server, which is started if needed.

If a client check fails and no server is running, the server checks are skipped (starting the server would fail or hang anyway),
so fix the reported problems and run it again.

Each line has a status, and some have a `->` hint with the fix:

| Status   | Meaning                                                    |
|----------|------------------------------------------------------------|
| `[ OK ]` | all good                                                   |
| `[INFO]` | worth knowing, nothing to fix                              |
| `[WARN]` | works, but probably not as you intended                    |
| `[FAIL]` | broken, the server or a feature won't work until it's fixed |

`deder doctor` exits with `1` if any check fails, so you can use it in scripts and CI.

Example output:

```
Client checks:
[INFO] Client: 0.24.0 (Mac OS X aarch64)
[ OK ] Java: openjdk version "21.0.5" 2024-10-15
[INFO] Cache: /Users/me/Library/Caches/Deder
[ OK ] Project: deder.pkl found, server version: 0.24.0 (deder.pkl amends)
[WARN] server.properties: Unknown property 'logLvl', it is ignored
       -> Did you mean 'logLevel'?
[INFO] Server: not running, it will be started for the server-side checks
[INFO] BSP: .bsp/deder-bsp.json not found
       -> Run `deder bsp install` if you use IntelliJ (Metals detects Deder automatically)
...
```

## Client checks

| Check               | What it checks                                                                                                                                                                                                                                                                                                       | How to fix                                                                                                                                 |
|---------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------|
| `Client`            | Prints the client version, OS and architecture.                                                                                                                                                                                                                                                                       | -                                                                                                                                          |
| `Java`              | The `java` on `PATH`, which is the one used to start the server. Fails if it is missing or older than JDK 21.                                                                                                                                                                                                       | Install JDK 21+ and put it first on `PATH`.                                                                                               |
| `Cache` | The [global cache directory](/reference/files-layout.html#global-cache) in use. Mentions the old `~/.deder/cache/` while it exists. | Delete `~/.deder/cache/`, it is no longer used. |
| `Project`           | `deder.pkl` exists in the current directory. Shows which server version will be used: `localPath`, the `version` property, the Deder config version in `PklProject`, or the latest release.                                                                                                                                        | Run Deder from the project root, or create a project with `deder import`.                                                                 |
| `server.properties` | Validates [`.deder/server.properties`](/reference/server-properties.html). Warns about unknown (e.g. misspelled) properties and suggests the closest known one. Fails on values the server would reject: non-numeric or too small numbers, an invalid `logTotalSizeCap`, or a `localPath`/`testRunnerLocalPath` that doesn't exist. Warns about an unknown `logLevel`, because logging then silently falls back to `DEBUG` (note that `WARNING` is not valid here, use `WARN`). | Fix or remove the property. After changing the file, restart the server with `deder shutdown`.                                         |
| `Server`            | Whether a server is running and accepts connections on `.deder/server-cli.sock`. Fails if a Deder server process holds `.deder/server.lock` but does not respond. Warns when the running version is not the configured one.                                                                                                                                                      | Run `deder shutdown` to stop the stuck server, and check `.deder/logs/server.log` for what happened.                                     |
| `BSP`               | `.bsp/deder-bsp.json` exists and points at an executable client. Warns about other build servers' configs in `.bsp/`, because IDEs may then connect to another build server or ask which one to use.                                                                                                                 | Run `deder bsp install`. Delete other `.bsp/*.json` files if you only use Deder.                                                         |

## Server checks

| Check       | What it checks                                                                                                                                       | How to fix                                                                                                                                           |
|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|
| `Server`    | Prints the server version, PID and the JVM it runs on.                                                                                               | -                                                                                                                                                    |
| `Versions`  | Compares client and server versions. They don't have to match, so a difference is only a warning.                                                    | If something misbehaves, update the client or the `amends` version in `deder.pkl`.                                                                  |
| `deder.pkl` | Evaluates `deder.pkl` and shows the number of modules, or the Pkl evaluation error.                                                                  | Fix the config. The server reloads it automatically on save.                                                                                        |
| `Plugins`   | Every configured plugin loaded, with its number of tasks, or the error it failed with.                                                              | See the error, or `.deder/logs/server.log`. See [Plugins](/howtos/plugins.html).                                                                   |
| `BSP`       | Whether BSP is enabled in `deder.pkl`. Warns when it is disabled but `.bsp/deder-bsp.json` exists, because the IDE then cannot connect. `bspEnabled` defaults to `false` when the `CI` environment variable is set. | Set `bspEnabled = true` and restart the server with `deder shutdown`.                                                                               |

## When doctor isn't enough

- Server logs are in `.deder/logs/server.log`. Set `logLevel=DEBUG` in `.deder/server.properties` for more detail.
- Client logs are in `.deder/logs/client/`, one file per client run.
- `deder shutdown` followed by any command restarts the server with a fresh state.
