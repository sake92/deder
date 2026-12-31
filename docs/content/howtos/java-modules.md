---
layout: howto.html
title: Java modules
---

# Java modules

Put a `module-info.java` in the module's sources, there is nothing to configure:

```java
module mylib {
  requires org.slf4j;
  exports mylib;
}
```

The `compile` task then passes the required modules, and those that they require, to javac as `--module-path`. `jar` contains
the `module-info.class`. A dependency without a `module-info.class` can be required by its automatic name.
Another Deder module must have its own `module-info.java` to be required.

- **For Java 8**, set `javaVersion = "8"` as usual: `module-info.java` is compiled for Java 9, everything else for Java 8.
  Java 8 ignores the `module-info.class`.
- **Tests and `run` use the classpath**, where the rules of Java modules don't apply. A `module-info.java` in the sources
  of a test module is ignored.
- **API docs** are also made without `module-info.java`.
- To set the module path yourself, add `--module-path` to `javacOptions`.
- **In a multi-release JAR**, `module-info.java` can also be in the sources for a newer Java version, see
  [multi-release JARs](/howtos/multi-release-jars.html#java-modules). Other Deder modules can't require such a module.
