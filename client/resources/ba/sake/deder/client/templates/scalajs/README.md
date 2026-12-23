# {{name}}

A [Scala.js](https://www.scala-js.org/) app built with [Deder](https://sake92.github.io/deder/).
Running it and its tests needs [Node.js](https://nodejs.org/).

```shell
deder exec -t runJs -m app          # run the app on Node.js
deder exec -t test                  # run the tests on Node.js
deder exec -t fastLinkJs -m app     # link to JavaScript: .deder/out/app/fastLinkJs/
deder exec -t fullLinkJs -m app     # optimized JavaScript, for production
deder bsp install                   # set up the project for your IDE (Metals, IntelliJ)
```

The build is defined in `deder.pkl`. Scala.js libraries use `::` before the version too,
e.g. `"org.scala-js::scalajs-dom::2.8.1"` for browser APIs.
