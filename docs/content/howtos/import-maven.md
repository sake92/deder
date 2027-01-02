---
layout: howto.html
title: Import a Maven project
---

# Import a Maven project

Run `deder import` in the project root, next to `pom.xml`:

```shell
deder import                # autodetects pom.xml
deder import --from maven   # explicit
```

Deder runs `mvn help:effective-pom` (or the project's `./mvnw` if there is one), so Maven must be installed
and able to resolve the build, including parent POMs and BOMs. It writes `deder.pkl` and `PklProject`, and backs up an existing `deder.pkl` to
`deder.pkl.bak1`, `.bak2`, ...

Each Maven module with sources (any packaging but `pom`) becomes a `CreateJavaModules`, or a `CreateScalaModules`
when it depends on `scala-library`/`scala3-library`, with `layout = "maven"`: a main module with the Maven
`artifactId` as its id, and a `<artifactId>-test` module. Parent and aggregator POMs only contribute what their
children inherit.

## What is mapped

| Maven                                                                  | `deder.pkl`                                                  |
|------------------------------------------------------------------------|--------------------------------------------------------------|
| `compile` and `runtime` dependencies                                   | `deps`                                                       |
| `provided` dependencies                                                | `compileOnlyDeps`, and `deps` of the test module             |
| `test` dependencies                                                    | `deps` of the test module                                    |
| `system` dependencies with a JAR inside the module                     | `jars`                                                       |
| dependencies on other modules of the build (`test-jar` → test module)  | `moduleDeps`                                                 |
| BOMs imported in `dependencyManagement`, and a parent POM from a repository (e.g. `spring-boot-starter-parent`) | `bomDeps`, see [below](#managed-versions) |
| other versions in `dependencyManagement`                               | `forcedVersions`                                             |
| classifiers, types, exclusions                                         | `,classifier=`, `,type=`, `,exclude=` in the dependency      |
| `Foo_2.13` artifacts in a Scala 2.13 module                            | `org::Foo:version`                                           |
| `release` / `target` / `source` of `maven-compiler-plugin` or `maven.compiler.*` | `javaVersion` (`1.8` becomes `8`), also of the test module |
| `source` and `target` without `release`, if a module for Java 8 uses hidden packages like `sun.misc` | `-source` and `-target` in `javacOptions` of all modules, because `javaVersion` hides these packages |
| `compilerArgs`, `compilerArgument`, `parameters`                       | `javacOptions`                                               |
| executions of `maven-compiler-plugin` with `multiReleaseOutput`         | `multiReleaseSources`, see [multi-release JARs](/howtos/multi-release-jars.html). |
| `annotationProcessorPaths`, or common processors (e.g. Lombok) among the dependencies | `javacAnnotationProcessorDeps`, or `javacAnnotationProcessorModuleDeps` for `annotationProcessorPaths` that are modules of the build. Those of `default-testCompile` are only in the test module |
| Surefire's `argLine` and `systemPropertyVariables` (as `-D`)           | `jvmOptions` of the test module. Options for the project's own Java module are changed for the classpath |
| Surefire's `environmentVariables`                                      | `forkEnv` of the test module                                 |
| executions that compile only `module-info.java`                        | nothing, Deder [compiles it](/howtos/java-modules.html)      |
| `--add-exports`, `--add-opens`, `--add-reads` and `--add-modules` in `.mvn/jvm.config`, or with `-J` in `compilerArgs`; `--add-exports` in `compilerArgs` | `JAVA_OPTS` in `.deder/server.properties`, see [below](#jvm-options-for-javac) |
| `scala-maven-plugin` `args`                                            | `scalacOptions`                                              |
| extra source and resource directories (also `build-helper-maven-plugin`) | `sources`, `resources`. They can be outside of the module, e.g. `"../src/main/java"` |
| `mainClass` of the jar, shade, assembly, exec or Spring Boot plugin    | `mainClass`, unless it belongs to another JAR (with a `classifier`) or to a program that Maven runs in a phase |
| repositories other than Maven Central                                  | `repositories`                                               |
| licenses, developers, SCM, URL, description                            | `publish = true` and `pomSettings`                           |
| `distributionManagement` repository (other than Sonatype)              | `publishTo = new MavenRepo { ... }`                          |

Test modules get the sbt test interface that lets Deder run JUnit tests (`jupiter-interface` for JUnit 5 and 6,
`junit-interface` for JUnit 4), also when JUnit comes from another dependency like `spring-boot-starter-test`.
JUnit 3 and 4 tests next to JUnit 5 ones also get `junit-vintage-engine`, if Surefire would run them: always since 3.6,
before that only if the Jupiter engine isn't a dependency. Test modules also
get `testParallelism = 1` unless Surefire is configured with `parallel`: Surefire runs test classes one after another,
and many Maven test suites rely on it.

## Shared settings

What several modules have in common, usually from a parent POM, is written once at the top of `deder.pkl`: a
`commonTemplate` with their options and dependencies, `basePomSettings` for publishing, and lists like `testJvmOptions` and
`commonTestDeps`. Only the beginning of a list can be shared, so that its order stays the same. Settings that would save just
a few lines stay in the modules.

## Managed versions

`dependencyManagement` also chooses the versions of transitive dependencies, so the import keeps it:

- BOMs become [`bomDeps`](/howtos/dependencies.html#how-to-use-a-bom), and dependencies whose version comes from them are
  written without it. A parent POM from a repository is used as a BOM too, if it manages any versions.
- Versions that these BOMs don't have, or have differently (e.g. because you override a property like
  `snakeyaml.version`), become [`forcedVersions`](/howtos/dependencies.html#how-to-force-the-version-of-a-library).
  So does the version of a dependency that is declared with another version than the managed one.
- Lists used by several modules are written once, as `boms` and `managedVersions`.

Deder runs `mvn help:effective-pom` once more for each BOM. If it can't read one, it warns and lists its versions in
`forcedVersions`. Exclusions of managed dependencies apply only to dependencies that a module declares itself.

Versions that nothing manages can still differ from Maven: it takes the one closest to your module in the dependency
tree, Deder the highest. Compare `deder exec -t depsTree` with `mvn dependency:tree`.

## Generated sources

If the build has plugins that can generate sources (from templates, grammars, `.proto` files, ...), the import runs Maven
up to the `process-test-resources` phase, without compiling. It copies the sources from `target/generated-sources` and
`target/generated-test-sources` to `src_generated/main` and `src_generated/test` of each module, and adds these directories
to `sources`.

Deder doesn't update these files when a template or grammar changes. Some generators have a
[Deder plugin](/howtos/plugins.html), e.g. for Protobuf: use it and delete the copies. Sources that a plugin puts
elsewhere, and generated resources, are not copied.

## JVM options for javac

Javac plugins like Error Prone need access to the JDK's internals, which Maven gets from `.mvn/jvm.config` or `compilerArgs`.
In Deder, javac runs inside the server, so the import adds these options to `JAVA_OPTS` in
[`.deder/server.properties`](/reference/server-properties.html). Run `deder shutdown` after the import, so that the server
starts with them. If you already have `JAVA_OPTS` there, the import doesn't change it, and tells you what to add.

`.deder` is usually ignored by Git, so other developers and CI need the same line in their `.deder/server.properties`.

## Differences from Maven

If something behaves differently than in Maven, e.g. more tests run, see
[Coming from Maven](/howtos/coming-from-maven.html).

## What is not mapped

The import warns about what it skips, including `excludes` and `testExcludes` of `maven-compiler-plugin`: Deder compiles
all files in the source directories, so move or delete the excluded ones. It also skips other additional executions of the
compiler and Surefire plugins: Deder compiles and tests a module once. It also warns about:

- `includes` and `excludes` of `maven-jar-plugin`: Deder puts all classes in the JAR
- programs and scripts that `exec-maven-plugin` and `maven-antrun-plugin` run in a phase like `process-classes`
- test classes that Surefire `excludes`, or skips because their names aren't like `*Test` or `Test*`: Deder's `test` runs them too, `deder exec -t test % '~a.SlowTest'` leaves them out
- `groups` and `excludedGroups` of Surefire, also when they are set in `<properties>`, see [framework arguments](/reference/testing.html#framework-arguments)
- resource filtering, if a file has placeholders like `${project.version}`: Deder copies resources as they are
- relocations of `maven-shade-plugin`: they need a `shadeRulesFile`, and the warning has the rules for it
- integration tests that Failsafe runs (`*IT`): Deder's `test` runs them too, `deder exec -t test % '~%IT'` leaves them out
- Kotlin sources
- TestNG tests: Deder doesn't run them
- options in Surefire's `argLine` that only Maven can resolve, like `-javaagent:${settings.localRepository}/...`

Some things it leaves out without a warning:

- other Maven plugins (Checkstyle, Enforcer, ...): look for a [Deder plugin](/howtos/plugins.html) or add a task
- resource `includes`/`excludes`; a module root used as a resource directory is left out
- profiles other than the ones active when the import runs
- static nested JUnit 5 classes: Maven skips them by default, Deder [runs them](/reference/testing.html#nested-junit-classes)

Then build and test:

```shell
deder exec -t compile
deder exec -t test
```
