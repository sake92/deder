---
layout: howto.html
title: Multi-release JARs
---

# Multi-release JARs

A [multi-release JAR](https://openjdk.org/jeps/238) has some classes more than once, for different Java versions.
A library can this way support Java 17, and still use an API that is new in Java 22 when it runs there.

Put the sources for newer Java versions in their own directories, and list the versions in `multiReleaseSources`:

```pkl
local const mylib: JavaModule = new {
  id = "mylib"
  javaVersion = "17"
  multiReleaseSources {
    ["22"] {} // sources in src-java22
  }
}
```

```
mylib
├── src/mylib/Memory.java          # Java 17 and newer
└── src-java22/mylib/Memory.java   # replaces it on Java 22 and newer
```

The default directory depends on the [layout](/reference/project-layout.html): `src-java22`, or `src/main/java22` with
`layout = "maven"` and the `sbt` ones. A version can also have its own directories and `javacOptions`:

```pkl
["22"] {
  sources { "src/main/java-22" } // instead of the default one
  javacOptions { "--add-modules=jdk.incubator.vector" } // added to those of the module
}
```

The `compile` task compiles `src-java22` too, with `--release 22`. Its classes go to `META-INF/versions/22` in the `jar`
and `assembly`, and its sources to the same place in the sources JAR.
They can use the classes from `src`, and those for older versions in `multiReleaseSources`.

- Set `javaVersion`: the versions in `multiReleaseSources` must be newer.
- The JDK that compiles the module, `javaHome` or the one that runs the Deder server, must support the newest version.
- Keep the public API the same in all versions: other modules are compiled against `src`, and API docs are made from it.
- Only Java sources are supported, also in Scala modules. Scala.js and Scala Native modules ignore `multiReleaseSources`.
- IDEs don't get these directories from Deder, because they would see each class twice.

### Java modules

A library for Java 8 can have its `module-info.java` in the sources for a newer version, e.g. `src-java11/module-info.java`.
It can export all packages of the module, also those that are only in `src`:

```java
module mylib {
  exports mylib;
}
```

Its class goes to `META-INF/versions/11/module-info.class`, where Java 11 and newer find it.
See [Java modules](/howtos/java-modules.html).

### Incubator modules

Incubator modules of the JDK, like the Vector API, are not loaded by default. Besides `--add-modules` in `javacOptions`,
the Deder server needs it too, because it loads the compiled classes for incremental compilation.
Add it to `.deder/server.properties` and restart the server with `deder shutdown`:

```properties
JAVA_OPTS=--add-modules=jdk.incubator.vector
```

Modules that run such code need `"--add-modules=jdk.incubator.vector"` in `jvmOptions`.

## Test all versions

The JVM looks for versioned classes only in JARs. So `run`, `test` and other tasks that need the runtime classpath use a
JAR of such a module instead of its classes directory, and get the classes for the Java version they run on.

To test the classes for an older Java version too, run the same tests again and tell the JVM which version to use:

```pkl
local const mylibModules = new CreateJavaModules {
  root = "mylib"
  template = new JavaModule {
    javaVersion = "17"
    multiReleaseSources { ["22"] {} }
  }
}.get

local const mylibJava17Test: JavaTestModule = (mylibModules.test) {
  id = "mylib-java17-test"
  jvmOptions { "-Djdk.util.jar.version=17" }
}

modules {
  ...mylibModules.all
  mylibJava17Test
}
```

This only changes which classes are loaded from JARs. To run the tests on a real Java 17, set `javaHome` instead.

## Assembly

If a dependency is a multi-release JAR, the `assembly` is one too, and keeps the versioned classes of the dependency.
To turn that off, set `Multi-Release` to `false` in the manifest:

```pkl
manifest {
  mainAttributes { ["Multi-Release"] = "false" }
}
```

An assembly with a `shadeRulesFile` has no manifest, so the JVM doesn't use its versioned classes.
