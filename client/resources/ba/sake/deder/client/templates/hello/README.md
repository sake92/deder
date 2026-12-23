# {{name}}

A Scala 3 app built with [Deder](https://sake92.github.io/deder/).

```shell
deder exec -t run -m app            # run the app
deder exec -t test                  # run the tests
deder exec -t run -m app --watch    # rerun on every change
deder exec -t assembly -m app       # build an uber JAR: .deder/out/app/assembly/out.jar
deder bsp install                   # set up the project for your IDE (Metals, IntelliJ)
```

The build is defined in `deder.pkl`. Add libraries under `deps`, e.g. `"com.lihaoyi::os-lib:0.11.10"`.
