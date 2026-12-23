# {{name}}

A library cross-built with [Deder](https://sake92.github.io/deder/) for Scala {{scala2Version}} and {{scalaVersion}},
each on the JVM, [Scala.js](https://www.scala-js.org/) and [Scala Native](https://scala-native.org/).
The Scala.js tests need [Node.js](https://nodejs.org/), Scala Native needs
[Clang and LLVM](https://scala-native.org/en/stable/user/setup.html).

```shell
deder modules                       # list the generated modules
deder exec -t test                  # run all tests, on every platform and Scala version
deder exec -t test -m %jvm%         # only the JVM tests
deder exec -t publishLocal          # publish to ~/.m2, after adding pomSettings
deder bsp install                   # set up the project for your IDE (Metals, IntelliJ)
```

Code shared by all platforms goes in `core/src`. Code for one platform goes in `core/src-jvm`,
`core/src-js` or `core/src-native`, and code for one Scala version in `core/src-2` or `core/src-3`.
