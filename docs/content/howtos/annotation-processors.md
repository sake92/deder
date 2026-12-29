---
layout: howto.html
title: Annotation processors
---

# Annotation processors

Put annotation processors, and javac plugins like ErrorProne, in `javacAnnotationProcessorDeps`:

```pkl
deps {
  "org.immutables:value-annotations:2.12.0"
}
javacAnnotationProcessorDeps {
  "org.immutables:value:2.12.0"
}
```

They run in their own classloader: they see the JDK, javac and their own dependencies, but not the libraries of the
Deder server. So `javacAnnotationProcessorDeps` must bring everything the processor needs.

## Use a module as a processor

An annotation processor or javac plugin can be a module of the same project, e.g. your own ErrorProne checks.
Put it in `javacAnnotationProcessorModuleDeps`:

```pkl
local const processor: JavaModule = new {
  id = "processor"
}

local const app: JavaModule = new {
  id = "app"
  javacAnnotationProcessorModuleDeps { processor }
}
```

Deder compiles `processor` first, and recompiles `app` when the processor changes. Its dependencies are included.
The processor is only used by the compiler: it doesn't go on the classpath of `app`. If `app` also needs its annotations,
put them in a separate module and add that one to `moduleDeps`.

Like any other processor it needs a service file, e.g.
`processor/resources/META-INF/services/javax.annotation.processing.Processor` with the name of its class.

If modules share a template, don't put `javacAnnotationProcessorModuleDeps` in a template that the processor module uses too:
it would depend on itself. For Scala compiler plugins see
[scalacPluginModuleDeps](/howtos/dependencies.html#how-to-use-a-module-as-a-scalac-plugin).

## ErrorProne

```pkl
javacOptions {
  "-XDcompilePolicy=simple"
  "--should-stop=ifError=FLOW"
  "-Xplugin:ErrorProne"
}
javacAnnotationProcessorDeps {
  "com.google.errorprone:error_prone_core:2.42.0"
}
```

ErrorProne uses javac internals, which the JDK hides by default. Without the options below it fails with an `IllegalAccessError`.
Where they go depends on whether the module sets `javaHome`.

### Without `javaHome`

Javac runs inside the Deder server, so the options go in `JAVA_OPTS` in `.deder/server.properties`, on one line:

```properties
JAVA_OPTS=--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED --add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED --add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED --add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED
```

Then restart the server with `deder shutdown`.

### With `javaHome`

Deder starts the `javac` of that JDK as a separate process, so add the options to `javacOptions`, each with a `-J` prefix:

```pkl
javacOptions {
  "-XDcompilePolicy=simple"
  "--should-stop=ifError=FLOW"
  "-Xplugin:ErrorProne"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED"
  "-J--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED"
  "-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED"
  "-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED"
}
```
