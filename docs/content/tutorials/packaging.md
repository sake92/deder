---
layout: tutorial.html
title: Packaging Tutorial
description: Deder Packaging Tutorial
---


# Packaging Tutorial

Create this `deder.pkl` file:

```pkl
amends "@deder/DederProject.pkl"

local const myappModules = new CreateScalaModules {
  root = "myapp"
  template = new {
    scalaVersion = "3.7.1"
    deps {
      "com.lihaoyi::pprint:0.9.5"
    }
    mainClass = "myapp.Main"
  }
  testTemplate = (template.asTest()) {
    deps {
      "org.scalameta::munit:1.3.6"
    }
  }
}.get

modules {
  ...myappModules.all
}
```

then add `myapp/src/myapp/Main.scala`:
```
package myapp

@main def Main() =
  println("Hello world!")
```

then run it just to verify it works: `deder exec -t run -m myapp`.  
You should see `Hello world!` printed in console.

## Packaging a JAR

Run the `jar` task:
```shell
deder exec -t jar -m myapp
# will print
# [myapp]
# .deder/out/myapp/jar/myapp.jar
```

then if you try to run it you will get an error (expected):
```shell
(base) sake@pop-os:~/projects/myapp$ java -jar .deder/out/myapp/jar/myapp.jar
Error: Unable to initialize main class myapp.Main
Caused by: java.lang.NoClassDefFoundError: scala/util/CommandLineParser$ParseError
```

This is expected because the `jar` task only bundles *your module classes* and nothing else!  
It does not go recursively through your module deps and add those JARs..

The `jar` task is used as part of publishing process. 
A `pom.xml` file will be distributed together with it, so that users of your jar (usually a library) know which dependencies it needs.
Then the build tool will download those and add to the classpath (you don't need to worry about this too much)


##  Packaging an assembly JAR (uber JAR)

If you build an *assembly JAR*, you will be able to run it:
```shell
deder exec -t assembly -m myapp
# will print
# [myapp]
# .deder/out/myapp/assembly/out.jar

java -jar .deder/out/myapp/assembly/out.jar
# Hello world!
```

This is because the `assembly` task does a lot more than just packaging your code.  
It will also:
- resolve the dependencies and add them to final JAR
- add your module classes to final JAR
- add a `META-INF/MANIFEST.MF` file with `Main-Class` entry, so you don't have to specify the main class on CLI

To run it in Docker, copy that one file into an image with a JRE:

```dockerfile
FROM eclipse-temurin:21-jre
COPY .deder/out/myapp/assembly/out.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
```

## Packaging a native executable

[GraalVM](https://www.graalvm.org/) compiles your app to an executable that starts fast and doesn't need Java.
Add a `graalvm` block to the module:

```pkl
template = new {
  // ...
  graalvm {}
}
```

then point `GRAALVM_HOME` to your GraalVM, and restart the server so that it sees it:

```shell
export GRAALVM_HOME=/path/to/graalvm
deder shutdown
deder exec -t graalvmNativeImage -m myapp

.deder/out/myapp/graalvmNativeImage/native-executable
# Hello world!
```

It can take a minute or more. The executable works only on the OS and architecture you build it on.
See the [GraalVM tasks](/reference/tasks.html#graalvm) for the options, and for libraries that use reflection.
