---
layout: howto.html
title: Environment Variables and JVM options
---

# Environment Variables and JVM options

## How to pass environment variables to run/test

You need to use the `forkEnv` property in module config:
```pkl
forkEnv {
  ["MY_VAR"] = "true"
}
```

Then you can read this env var when running your app with `deder exec -t run`,
or when you run tests with `deder exec -t test`.


## How to pass JVM options to run/test

You need to use the `jvmOptions` property in module config:
```pkl
jvmOptions {
  "-Xmx128m"
  "-XX:+PrintCompilation"
}
```



## How to use environment variables in deder.pkl

You can read environment variables in `deder.pkl` with Pkl's `read("env:NAME")`,
or `read?("env:NAME")` when the variable is optional:
```pkl
pomSettings {
  version = read?("env:RELEASE_VERSION")
}
```

These are evaluated by the **Deder server**, with the environment the server was started with.
The server is long-lived and shared by all CLI clients and the IDE, so it does not pick up
environment variables from later commands:
```shell
RELEASE_VERSION=1.0.0 deder exec -t publishLocal   # starts the server, publishes 1.0.0
RELEASE_VERSION=2.0.0 deder exec -t publishLocal   # same server, still publishes 1.0.0!
```

`deder clean` does not help, because the configuration itself still holds the old value.
After changing an environment variable that `deder.pkl` reads, restart the server:
```shell
deder shutdown
RELEASE_VERSION=2.0.0 deder exec -t publishLocal   # new server, publishes 2.0.0
```

This only applies to `deder.pkl`. Tasks that start processes, like `run` and `test`,
receive the environment of the command that started them.
