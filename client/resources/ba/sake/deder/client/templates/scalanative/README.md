# {{name}}

A [Scala Native](https://scala-native.org/) app built with [Deder](https://sake92.github.io/deder/).
Building it needs Clang and LLVM, see the [Scala Native setup](https://scala-native.org/en/stable/user/setup.html).

```shell
deder exec -t runNative -m app      # build and run the native executable
deder exec -t test                  # run the tests
deder exec -t nativeLink -m app     # build the executable: .deder/out/app/nativeLink/
deder bsp install                   # set up the project for your IDE (Metals, IntelliJ)
```

The build is defined in `deder.pkl`. Scala Native libraries use `::` before the version too, e.g. `"com.lihaoyi::os-lib::0.11.10"`.
