---
layout: howto.html
title: Use plugins
---

# Use plugins

Plugins add tasks to your modules. You add a plugin to your build, Deder loads it, and you run its tasks like any other.

See the [official plugins](https://sake92.github.io/deder-plugins/), or [write your own](/howtos/write-plugin.html).

## Add a plugin

For example, [Build Info](https://sake92.github.io/deder-plugins/plugins/build-info.html) generates a `BuildInfo` object.
Add its package to `PklProject` (see [Pkl packages](/reference/pkl-project.html#plugins)):

```pkl
dependencies {
  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@0.29.0" }
  ["build-info"] { uri = "package://sake92.github.io/deder-plugins/pkl/build-info@0.10.0" }
}
```

and configure it in `deder.pkl`:

```pkl
import "@build-info/BuildInfoPlugin.pkl" as BI

plugins {
  new BI.BuildInfoPlugin {
    config {
      modules {
        ["my-module"] { enabled = true }
      }
    }
  }
}
```

Deder reloads plugins when you change `deder.pkl`, no need to restart the server.

## Run its tasks

```shell
deder plugins                                  # configured plugins and their load status
deder tasks                                    # includes the plugin's tasks
deder exec -t buildInfoGenerate -m my-module
```

Some tasks also run as part of the build: `buildInfoGenerate` generates sources, so `compile` runs it.

## If a plugin doesn't load

If a configured plugin can't be loaded (its dependencies don't resolve, its config is invalid, a task name clashes...), `deder exec` fails with the plugin's error and runs nothing, whichever task or module you select.
The next `deder exec` tries to load it again. Commands like `deder plugins`, `modules`, `tasks`, `clean` and `doctor` still work, and so does the IDE, which shows the error.
A running `--watch` shows the error and continues when the plugin loads again.
