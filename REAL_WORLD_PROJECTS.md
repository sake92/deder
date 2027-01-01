# Real-world projects to try

Import existing Maven and sbt projects, build and test them with Deder, and turn what breaks into issues, fixes or docs.
Always with the latest `early-access` client and server.

Already tried: [Hardwood](https://github.com/hardwood-hq/hardwood), and TheAlgorithms/Java, TheAlgorithms/Scala, Mockito
and Cats in [jvm-build-tools-bench](https://github.com/sake92/jvm-build-tools-bench).

Picked on 2026-12-29 from their build files. "What it should tell us" was a guess at that point, see [Findings](#findings) for what happened.
Those not in the weekly run were tried again on 2027-01-01, except spring-petclinic-microservices.
"Files" counts all `.java` and `.scala` files in the repo, including tests and fixtures.

## Projects

Ordered by wave: small ones first, so basic problems are fixed before the big builds hit them.

### Wave 1: small, should mostly just work

| # | Project | Tool | Files | What it should tell us | Status |
|---|---|---|---|---|---|
| 1 | [jsoup](https://github.com/jhy/jsoup) | Maven | 216 | Multi-release JAR, extra `java11` test sources, `module-info.java`, japicmp plugin | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |
| 2 | [HikariCP](https://github.com/brettwooldridge/HikariCP) | Maven | 114 | Runs its own class after `compile` to generate classes (Javassist): is there a way to do that in Deder? JUnit 4, Testcontainers | tried, compiles, but the tests need the generated classes (F18) |
| 3 | [commons-lang](https://github.com/apache/commons-lang) | Maven | 667 | Parent POM from a repository, Java 8 target, 9 profiles. One big module with many tests: test speed | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |
| 4 | [spring-petclinic](https://github.com/spring-projects/spring-petclinic) | Maven | 50 | Spring Boot parent and BOM, spring-boot plugin, `git-commit-id`, native image | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |
| 5 | [scala-parser-combinators](https://github.com/scala/scala-parser-combinators) | sbt 1 | 53 | JVM/JS/Native × Scala 2.12/2.13/3, version-specific source directories, MiMa, JUnit on JS and Native | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |
| 6 | [scalachess](https://github.com/lichess-org/scalachess) | sbt 2 | 194 | Weaver and munit in one build, snapshot4s, JMH plugin, JitPack repository | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |
| 7 | [Ox](https://github.com/softwaremill/ox) | sbt 2 | 246 | `projectMatrix`, Scala 3 with virtual threads, `Test / javaOptions`, mdoc plugin | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) |

### Wave 2: multi-module and code generation

| # | Project | Tool | Files | What it should tell us | Status |
|---|---|---|---|---|---|
| 8 | [spring-petclinic-microservices](https://github.com/spring-petclinic/spring-petclinic-microservices) | Maven | 73 | Several Spring Boot apps in one build: Spring Cloud BOMs, running many apps at once with `--watch` | works unedited: 39 tests pass, like Maven |
| 9 | [Gson](https://github.com/google/gson) | Maven | 271 | 7 modules, templated sources, protobuf plugin, a JPMS test module, ProGuard, `testExcludes` | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml): 4980 tests pass, without the suite that needs ProGuard and the `test-jpms` tests, which must run as a Java module |
| 10 | [JavaParser](https://github.com/javaparser/javaparser) | Maven | 2,129 | JavaCC grammar (no Deder plugin for it), templated sources, JUnit Vintage, tests in separate modules | compiles unedited, in the weekly run since [#290](https://github.com/sake92/deder/pull/290). 6502 tests pass, without 8 suites that need Maven's `target` directory and most of the JBehave tests (F83) |
| 11 | [pac4j](https://github.com/pac4j/pac4j) | Maven | 1,030 | 16 modules, Lombok, many dependencies. One module has a Kotlin file: how does the import handle that? | tried, all but `pac4j-openid4vp` compile unedited (Kotlin, F39). Without it 2234 tests pass |
| 12 | [zio-json](https://github.com/zio/zio-json) | sbt 1 | 164 | 5 source generators in `build.sbt` (Sourcegen plugin), zio-test, macros, JVM/JS/Native | all 104 modules compile unedited, and the tests run on all platforms: 5847 pass, 23 fail (golden tests that look for a `target` directory) |
| 13 | [GitBucket](https://github.com/gitbucket/gitbucket) | sbt 1 | 280 | A real app: 141 Twirl templates (Twirl plugin), WAR packaging, container `javaOptions` | compiles unedited with [#228](https://github.com/sake92/deder/pull/228) on Scala 2.13. Its Scala 3 build fails in sbt too. 292 tests pass with two tweaks ([#230](https://github.com/sake92/deder/pull/230)), without the suites that need Docker or the web app packaged by sbt |
| 14 | [ScalaPB](https://github.com/scalapb/ScalaPB) | sbt 2 | 474 | 197 `.proto` files generated by the build's own compiler plugin (Protobuf plugin), `projectMatrix`, shared `jvm-native` sources | 121 of 124 modules compile unedited, without the tests of `e2eWithJava` on Scala.js (F47). 4613 tests pass, and the 6 that failed pass with [#280](https://github.com/sake92/deder/pull/280) |

### Wave 3: big ones, for scale and speed

| # | Project | Tool | Files | What it should tell us | Status |
|---|---|---|---|---|---|
| 15 | [Dropwizard](https://github.com/dropwizard/dropwizard) | Maven | 933 | About 40 POMs, own BOMs: import time, parallel compile and tests against `mvn -T` | in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml) with one edit, `maxTestForks = 1` for a module whose tests share a database file (F38). All 74 modules compile, and the tests pass without 2 suites |
| 16 | [Error Prone](https://github.com/google/error-prone) | Maven | 2,115 | `--add-exports` everywhere, annotation processors built in the same repo, `testExcludes` that avoid a cycle | all main modules compile unedited, 16 of 18 in total. The tests of `check_api` and `core` don't, because of `testExcludes` |
| 17 | [Cats Effect](https://github.com/typelevel/cats-effect) | sbt 1 | 465 | sbt-typelevel, cross-platform, mixed Java and Scala, tests that get another module's classpath as a system property | works unedited, in the weekly run since [#290](https://github.com/sake92/deder/pull/290): all 198 modules compile, and all 4700 JVM tests on Scala 3 pass |
| 18 | [Tapir](https://github.com/softwaremill/tapir) | sbt 2 | 1,315 | About 95 matrix projects × Scala versions × platforms: size of the imported `deder.pkl`, config load time, `modules` and `plan` speed | 748 of 756 modules compile unedited, only `tapir_finatra_server` fails (F36) and blocks 6. JVM tests on Scala 3 with [#284](https://github.com/sake92/deder/pull/284): 6550 pass, 522 fail (F80), and the 3 suites that couldn't start pass with [#287](https://github.com/sake92/deder/pull/287). The import takes 8 min, most of it in sbt |
| 19 | [lila](https://github.com/lichess-org/lila) | sbt 2 | 1,574 | The Lichess server: many modules, one big Scala 3 app. Incremental compile speed, BSP import, custom Maven repositories | works unedited with [#225](https://github.com/sake92/deder/pull/225): 172 modules, all 606 tests pass |
| 20 | [Pekko](https://github.com/apache/pekko) | sbt 1 | 3,528 | The hardest one: mixed Java and Scala, custom test configurations, protobuf, Boilerplate, OSGi, very many tests | imports with [#283](https://github.com/sake92/deder/pull/283). Only `pekko_stream` fails, on both Scala versions (F44), but it blocks 104 of 166 modules. 7000 actor tests pass, 9 of them only when run again |

### Wave 4: well-known ones

| # | Project | Tool | Files | Status |
|---|---|---|---|---|
| 21 | [Jackson Databind](https://github.com/FasterXML/jackson-databind) | Maven | 1,457 | works unedited, in the [weekly run](https://github.com/sake92/deder/actions/workflows/real-projects.yaml): all 6989 tests pass |
| 22 | [Netty](https://github.com/netty/netty) | Maven | 3,759 | in the weekly run: 125 of 126 modules compile, and 26,739 tests of `common`, `buffer` and the codecs without a native library pass. `netty-testsuite-jpms` needs module names that a Maven plugin adds. The other tests weren't run |
| 23 | [Guava](https://github.com/google/guava) | Maven | 3,312 | in the weekly run: compiles unedited on JDK 25, all 1,471,568 tests pass |
| 24 | [ZIO](https://github.com/zio/zio) | sbt 1 | 1,114 | works unedited: 388 of 390 modules compile, the other two are `scalafixOutput` (F63) and its tests. JVM tests on Scala 3: 5470 pass. Most of the 23 that don't are made to fail, 3 need `mvn` and a system property, 6 passed when run again. Import 4 min |
| 25 | [http4s](https://github.com/http4s/http4s) | sbt 1 | 685 | 298 of 300 modules compile unedited, without `site` and its tests: `cryptobits_3:1.3` isn't on Maven Central, not compared with sbt. JVM tests on Scala 3: 3957 pass, 6 fail because they expect resources in the same directory as the classes |

### Reserves

If one of these is a dead end, or to dig further into an area:

- Maven: Apache Maven (Modello generators), PDFBox, Vavr (sources generated by a Scala script), client_java
- sbt: Circe, FS2, doobie (`projectMatrix`, needs databases), sttp, jsoniter-scala, Caliban (Caliban plugin),
  munit, Play (Play and Twirl plugins), Laminar (Scala.js only)

Left out: MapStruct and Jdbi (parts are in Kotlin), Kafka, Calcite and JUnit Pioneer (Gradle), Finagle (sbt 1.7), Spark and
Flink (too big to iterate on).

## For each project

1. **Baseline**: clone at a pinned commit, compile and test with the original build tool. Tests that fail there don't count against Deder.
2. **Import**: `deder import`, without editing. Note the time, the warnings, and what is missing without a warning.
3. **Compile**, then fix `deder.pkl` by hand until it works. Every manual fix is an import bug, a missing feature, or something to document.
4. **Test**: compare the *number* of tests with the original build, not only that they pass. Tests that silently don't run are the worst bug.
5. **Plugins**: replace the generators and checks with Deder plugins where there is one, list the missing ones.
6. **Package**: `assembly`, `publishLocal`, compare JAR contents and the POM with the original.
7. **Speed**: clean compile, no-op compile, compile after a change in a core module, tests. One build at a time, dependencies already downloaded, median of 3 runs.

Clone them outside this repo. Move good candidates for speed comparisons to jvm-build-tools-bench.

## Scala CLI projects

Tried on 2026-12-31, imported with `deder import --move-files`:

| Project | Platform | Tests in Deder | Edits |
|---|---|---|---|
| [metals-standalone-client](https://github.com/jpablo/metals-standalone-client) | JVM | 64 pass | none |
| [ast-explorer](https://github.com/scalameta/ast-explorer) | Scala.js | 3 pass | none |
| [CrateToM3U](https://github.com/MartinHH/cratetom3u) | JVM | 7 pass | a `BuildInfo` object |
| [scala-monitor](https://github.com/polyvariant/scala-monitor) | Scala Native | 100 pass, with the fix for F66 | a `BuildInfo` object |
| [Iskra](https://github.com/VirtusLab/iskra) | JVM (Spark) | 50 pass, with the fix for F67 | Java 17, `--add-opens` for Spark, suites one by one |

## Findings

In the order they were found. Unless a PR is linked, they are not fixed.

| # | Project | Finding | Kind |
|---|---|---|---|
| F1 | jsoup, commons-lang | **One test name can fail a whole fork.** `TokenQueueTest` has a parameterized test with half a surrogate pair (`"\uD834"`) in its name. Writing the results JSON fails (`illegal char sequence of surrogate pair`), so all suites of that fork are errors, also those that passed. The CLI prints no reason, and the one in the results file is wrong: "Forked JVM crashed before tests could run". Which suites fail depends on how they are spread over forks. See `ForkedTestMain` | Deder bug, fixed in [#205](https://github.com/sake92/deder/pull/205) |
| F2 | parser-combinators | **JUnit tests on Scala.js and Scala Native never run, and the result is `PASSED` with 0 tests.** There `org.junit.Test` is a Scala class and not a Java annotation, so `isAnnotationPresent` in `DederTestDiscovery.matchesFingerprint` can't see it. The framework is found, with 0 test classes. sbt runs 70 tests on each platform | Deder bug, fixed in [#206](https://github.com/sake92/deder/pull/206) |
| F3 | parser-combinators | Related to F2: a test module that has test sources and a test framework, but finds 0 tests, passes without a warning | Missing feature. Shown in the summary since [#219](https://github.com/sake92/deder/pull/219), the run still succeeds |
| F4 | parser-combinators | Scala.js tests don't compile on 2.13 and 3 ("Java annotation Test is abstract"). The import puts `junit:junit` before `scalajs-junit-test-runtime`, sbt has them the other way around, and both contain `org.junit.Test`. The renderer writes the dependencies common to all Scala versions first, then the `when` blocks | sbt import bug. Fixed in [#218](https://github.com/sake92/deder/pull/218) |
| F5 | parser-combinators | `scalacOptions` are lost without a warning (`-Werror`, `-Wunused`, `-Wconf`, ...). `sbt-build-extract` exports `projectRef / scalacOptions`, but they are set in `Compile / scalacOptions`. `javacOptions` is read the same way | sbt import bug, in sbt-build-extract. Export fixed in [sbt-build-extract#4](https://github.com/sake92/sbt-build-extract/pull/4). Tests need their own options, or `-Werror` fails them on `-Xlint` warnings that sbt does not show: exported in [sbt-build-extract#5](https://github.com/sake92/sbt-build-extract/pull/5). Used by Deder in [#217](https://github.com/sake92/deder/pull/217) |
| F6 | jsoup | Multi-release sources (`src/main/java11`) are lost without a warning, although they are supported. jsoup disables `default-compile` (`<phase>none</phase>`), and then `PomPlugin.additionalExecutions` returns nothing, which also hides the warnings about skipped executions | Maven import bug, fixed in [#212](https://github.com/sake92/deder/pull/212) |
| F7 | both | After `deder import` with early-access, nothing works: `PklProject` gets config `0.28.1`, which isn't published (404). The import does say to check the version, but there is no published one with the new schema. Workaround below | Early-access problem. Releases work: their config is published, e.g. `0.29.0` |
| F8 | jsoup, HikariCP | `src/main/java11/module-info.java` needs the module path ("module not found: org.jspecify"). JPMS is under "Waiting for demand" in TODO.md: this is some. Without that file everything works, but the JAR lacks `module-info.class`. HikariCP has it in `src/main/java`, so there nothing compiles at all | Done in [#241](https://github.com/sake92/deder/pull/241) |
| F9 | jsoup | `mainClass` is wrong: it comes from the `jar-examples` execution, which builds another JAR. The main JAR of Maven has no `Main-Class` | Fixed in [#254](https://github.com/sake92/deder/pull/254) |
| F10 | jsoup | `excludes` of `maven-jar-plugin` are ignored without a warning, so the JAR has the `org/jsoup/examples` classes. `META-INF/jsoup/LICENSE` is missing too | [#254](https://github.com/sake92/deder/pull/254): a warning for `excludes` |
| F11 | jsoup | Failsafe's `*IT` classes run as unit tests: 83 suites instead of 76. They can be left out with `~%IT`. The import could say so | [#254](https://github.com/sake92/deder/pull/254): a warning |
| F12 | parser-combinators | `publish` stays `false` for a published sbt project, the Maven import sets it to `true` | Fixed in [#255](https://github.com/sake92/deder/pull/255), for projects with a license |
| F13 | parser-combinators | The JAR has no `Automatic-Module-Name` or OSGi headers, and the import doesn't mention it | [#255](https://github.com/sake92/deder/pull/255) for `Automatic-Module-Name`, a warning for OSGi headers |
| F14 | jsoup | Running selected test classes compiled `jsoup` again, although no source changed: the arguments are part of the cache key of every task | Deder bug, should be fixed by [#201](https://github.com/sake92/deder/pull/201), not retested here |
| F15 | spring-petclinic | **No tests run after the import, and the result is `PASSED`** (F3). JUnit comes in transitively, through `spring-boot-starter-*-test`. The import only looks at direct `org.junit.jupiter` dependencies, so it doesn't add `jupiter-interface`. Probably every Spring Boot project | Maven import bug, fixed in [#208](https://github.com/sake92/deder/pull/208) |
| F16 | HikariCP | **The first build fails with "not found" for a JAR in `~/.m2`, if Maven left only its POM there.** `~/.m2` is the last repository, but that only helps when Coursier has the POM from Central in its cache. Reproduced with a one-dependency project and an empty `COURSIER_CACHE` | Deder bug, fixed in [#207](https://github.com/sake92/deder/pull/207) |
| F17 | scalachess | A `testKit % "compile->test"` dependency is lost without a warning, so `bench` doesn't compile | sbt import bug, fixed in [#213](https://github.com/sake92/deder/pull/213) |
| F18 | HikariCP | Maven runs a class of the project after `compile` (`exec-maven-plugin`), which generates more classes. There is nothing like that in Deder without a plugin, and the import doesn't mention it | [#254](https://github.com/sake92/deder/pull/254): a warning. Deder still has nothing like it without a plugin |
| F19 | scalachess | One test file doesn't compile: "Macro code depends on object newtypes$SameRuntime [...] but could not be loaded". It compiles with sbt. Happens every time, because `scalalib-core_3` was taken for Scala Native's `scalalib` | Deder bug, fixed in [#215](https://github.com/sake92/deder/pull/215) |
| F20 | Ox | Scala Native tests don't link ("Unreachable symbols found"). The import drops `nativeConfig ~= { _.withMultithreading(true) }` without a warning, and Deder showed the reason only in the server log. With `multithreading = true` all 963 tests pass | Error shown and import warns since [#221](https://github.com/sake92/deder/pull/221). `nativeConfig` and Scala.js `moduleKind` imported in [#222](https://github.com/sake92/deder/pull/222) |
| F21 | commons-lang | Static nested JUnit 5 classes run on their own (`DefaultLocaleExtensionTest$TestFailure`), and two of them fail on purpose. Surefire leaves out nested classes by default, but sbt runs these too, so Deder keeps running them. While checking this: nested JUnit 4 classes ran twice with `@RunWith(Enclosed.class)` | Not a bug for JUnit 5, documented. JUnit 4 fixed in [#220](https://github.com/sake92/deder/pull/220) |
| F22 | Ox | The import uses the `DederTpolecat` template for builds with sbt-tpolecat, and it adds `-Werror` when `CI` is set. Ox's sbt build has no fatal warnings with or without `CI`, so the imported one compiles locally and fails in CI | Import bug, fixed in [#211](https://github.com/sake92/deder/pull/211) |
| F23 | scalachess | Tests run in the module's directory. sbt runs them in the project root unless they are forked, so a test that opens `test-kit/src/test/resources/...` fails | Fixed in [#245](https://github.com/sake92/deder/pull/245): `testWorkingDir = "project"`, set by the import |
| F24 | scalachess | The import loses `semanticdbEnabled := true`. Deder turns SemanticDB off when `CI` is set, and then two `@nowarn` annotations count as unused, so with `-Werror` it compiles locally but not in CI. Probably fixed together with F5 | sbt import bug. Export fixed in [sbt-build-extract#4](https://github.com/sake92/sbt-build-extract/pull/4). Used by Deder in [#217](https://github.com/sake92/deder/pull/217) |
| F25 | Scala Native | A build that doesn't set `multithreading` gets Scala Native's "detect" in sbt, but Deder always passes `false`, so code with threads fails to link | "Detect" is the default in [#223](https://github.com/sake92/deder/pull/223) |
| F26 | lila | Files made by `resourceGenerators` are lost without a warning, so `TranslationTest` fails: the translations are missing. Generated sources are copied to `src_generated`, resources should be too | [#225](https://github.com/sake92/deder/pull/225) |
| F27 | found while testing | **The client exited with 0 when the server was killed or stopped before the command finished**, so tests could "pass" without running | Deder bug, fixed in [#224](https://github.com/sake92/deder/pull/224) |
| F28 | Gson, Dropwizard, Error Prone | ErrorProne needs `--add-exports` options. Gson and Dropwizard have them in `.mvn/jvm.config`, the import doesn't mention that they belong in `JAVA_OPTS`, and compiling fails with an `IllegalAccessError` | [#235](https://github.com/sake92/deder/pull/235) for `.mvn/jvm.config`, [#254](https://github.com/sake92/deder/pull/254) for `pom.xml` |
| F29 | Gson, JavaParser | `templating-maven-plugin` (`src/main/java-templates`) is ignored without a warning, so `GsonBuildConfig` is missing | [#239](https://github.com/sake92/deder/pull/239) |
| F30 | Gson | `<excludes>` of `maven-compiler-plugin` are ignored, so `module-info.java` is compiled with Java 8 and fails | [#241](https://github.com/sake92/deder/pull/241) |
| F31 | Gson | `proto` tests don't compile: classes generated from `.proto` files are missing, without a warning. There is a Deder Protobuf plugin | [#239](https://github.com/sake92/deder/pull/239) |
| F32 | zio-json, Tapir | **Custom source directories like `scala-2.x`, `scala-2.13+` or `scala-3-2.13+` are lost without a warning.** `SbtProjectAnalyzer` takes every `scala-<digit>...` directory for a standard one | [#225](https://github.com/sake92/deder/pull/225) |
| F33 | Pekko | **Java sources that use Scala ones don't compile.** sbt compiles them together (`Mixed`), Deder's default is `java-then-scala`, and the import doesn't set `compileOrder` | [#225](https://github.com/sake92/deder/pull/225) |
| F34 | ScalaPB | sbt projects with the same base directory (`e2e` for each Scala version and platform, `benchmarks`) share one `src_generated`, so they get each other's generated sources | [#228](https://github.com/sake92/deder/pull/228) |
| F35 | GitBucket | Generated Twirl templates are copied from `.../twirl/main` to `src_generated`. The build's `-Wconf:...src=twirl/.*:s` doesn't match there, and with `-Werror` 815 warnings are errors | [#228](https://github.com/sake92/deder/pull/228) |
| F36 | Tapir | `tapir_finatra_server` fails with "Conflicting dependencies": two libraries want different guice versions, 5.1.0 and `[4.0,5.0)`. sbt ignores the range and uses 5.1.0. Deder reports it, on purpose | Works with `forcedVersions { "com.google.inject:guice:5.1.0" }`, described in "Coming from sbt" |
| F37 | Dropwizard | `environmentVariables` of `maven-surefire-plugin` are ignored without a warning, so 4 tests fail | Fixed in [#254](https://github.com/sake92/deder/pull/254), as `forkEnv` |
| F38 | Dropwizard | 7 tests that pass in Maven failed. 4 needed environment variables (F37). 2 use the same database file from two test JVMs, they need `maxTestForks = 1`. The last one reads the console output, where Mockito prints a message because the import leaves out its `-javaagent` | [#259](https://github.com/sake92/deder/pull/259): a warning about the `-javaagent`, the others work |
| F39 | pac4j | Kotlin sources are ignored without a warning | [#254](https://github.com/sake92/deder/pull/254): a warning |
| F40 | JavaParser | Sources generated by JavaCC are missing, without a warning | [#239](https://github.com/sake92/deder/pull/239) |
| F41 | Cats Effect | The compiler crashed on `cats_effect-native-3.3.9` ("stale symbol"), every time. In sbt it compiles | It doesn't crash anymore, cause unknown. Source files now have a fixed order ([#260](https://github.com/sake92/deder/pull/260)) |
| F42 | Tapir | sbt plugin modules (`sbtPlugin := true`) don't compile, the `sbt` dependency is missing | [#225](https://github.com/sake92/deder/pull/225) |
| F43 | Pekko | **`dependsOn(x % "optional->compile")` is lost without a warning**, so `pekko_serialization_jackson` doesn't compile | [#228](https://github.com/sake92/deder/pull/228) |
| F44 | Pekko | `pekko_stream` uses classes of a shaded JAR (`protobuf-v3`) that the sbt build makes with sbt-assembly, in its own `packageBin` task | The import can't read such tasks |
| F45 | Tapir | The `sbt` layout always adds `scala-2.13+` to Scala 3 modules. Tapir's build doesn't, and has the same class in `scala-2.13+` and `scala-3`, so `tapir_core` doesn't compile for Scala 3 | [#229](https://github.com/sake92/deder/pull/229) |
| F46 | Tapir | `tapir_vertx_server_cats` and `_zio` on 2.12 failed because of a warning, "Class io.vertx.codegen.annotations.GenIgnore not found". That library is a `provided` dependency of another module, which sbt passes on with `provided->provided` | Fixed in [#261](https://github.com/sake92/deder/pull/261) |
| F47 | ScalaPB | `unmanagedSources / excludeFilter` is ignored without a warning. Deder has no source excludes, on purpose | [#255](https://github.com/sake92/deder/pull/255): a warning |
| F48 | Tapir | The build skips the tests of `tapir_http4s_server` on Scala Native with `Test / skip := true`. The import ignores that, and they don't compile | [#234](https://github.com/sake92/deder/pull/234) |
| F49 | GitBucket | `Test / javaOptions` isn't imported, only a warning. GitBucket sets `-Dgitbucket.home` there: without it the tests write to `~/.gitbucket`. Cats Effect needs `javaOptions` too | [#234](https://github.com/sake92/deder/pull/234) |
| F50 | Guava | **`sources { "src" }` is dropped without a warning in every layout except `default`**: `CreateJavaModules` and `CreateScalaModules` take `"src"` for the default value. A Maven module with its code in `src` compiles 0 sources and is reported as compiled | [#238](https://github.com/sake92/deder/pull/238) |
| F51 | Netty, Jackson | Sources that the Maven build generates are missing, without a warning: `groovy-maven-plugin` in `netty-common`, `replacer` in Jackson. Same for Gson (F29, F31) and JavaParser (F29, F40). The sbt import copies them. With that one directory added, Netty goes from 8 failed modules to 1 | [#239](https://github.com/sake92/deder/pull/239) |
| F52 | Jackson, Netty | `module-info.java` in `src/main/java` fails with "module not found", like F8. Jackson has it for main and tests, Netty only in `testsuite-jpms` | [#241](https://github.com/sake92/deder/pull/241), tests stay on the classpath |
| F53 | Guava | `source` and `target` become `javaVersion`, which javac gets as `--release`. That hides `sun.misc.Unsafe`, so Guava doesn't compile | Fixed in [#243](https://github.com/sake92/deder/pull/243) |
| F54 | Guava | `-J--add-exports` in `compilerArgs` (with `fork`) don't reach javac in the server, Error Prone needs them in `JAVA_OPTS`. Like F28, for `pom.xml` | Fixed in [#243](https://github.com/sake92/deder/pull/243) |
| F55 | Guava | Options of a compiler execution with `combine.self="override"` were added to those of the module, so Error Prone ran there too. `-sourcepath` was imported with the absolute path of this machine | Fixed in [#243](https://github.com/sake92/deder/pull/243): `-sourcepath` is left out, and Deder compiles `module-info.java` itself ([#241](https://github.com/sake92/deder/pull/241)) |
| F56 | Guava | **The server runs out of memory after 518,000 tests** in `guava-testlib-test`, with a 3 GB heap. It fails while it hashes the results, about 200 MB of JSON | [#237](https://github.com/sake92/deder/pull/237) |
| F57 | zio-json | sbt runs tests that aren't forked in the root of the build, Deder in the directory of the module. A test with a relative path fails. No option to change it | Fixed in [#245](https://github.com/sake92/deder/pull/245), like F23 |
| F58 | Netty | 4 `NativeImageHandlerMetadataTest` fail, one per module. They skip classes in a folder named `test-classes`, which only Maven has | Not a Deder bug |
| F59 | Jackson | `ClassUtilTest#testFindEnumType` fails only in Deder. It was run without `module-info.java` | Fixed in [#243](https://github.com/sake92/deder/pull/243) |
| F60 | http4s | **A developer without an email makes the whole `deder.pkl` invalid** (`email: String(!isEmpty)`), so nothing works after the import. The Maven import skips such developers with a warning | [#240](https://github.com/sake92/deder/pull/240) |
| F61 | ZIO | `scalajs-test-interface` is always left out, because Deder adds it to tests. `zio-test-sbt` needs it in its main code, so it doesn't compile for Scala.js | [#240](https://github.com/sake92/deder/pull/240) |
| F62 | ZIO | `zio-js` on Scala 2.12 failed because of "is annotated @inline but could not be inlined" warnings. The import changed the order of compiler options | Fixed in [#258](https://github.com/sake92/deder/pull/258) |
| F63 | ZIO | `scalafixOutput` has the expected output of Scalafix rules and doesn't compile. It doesn't compile in sbt either | Not a Deder bug |
| F64 | Guava | 5 JUnit 3 classes are reported as failed, "has no public constructor". Only a suite in another class can create them, Guava's `pom.xml` excludes them by name | Fixed in [#264](https://github.com/sake92/deder/pull/264) |
| F65 | Guava | Tests depend on Jimfs, which brings a released `guava` JAR (33.4.8). In Maven the build's own `guava` module replaces it, in Deder both are on the classpath, the module first. `WriteReplaceOverridesTest` finds a class that only the JAR has, and fails | Fixed in [#244](https://github.com/sake92/deder/pull/244): the module replaces the JAR, like in Maven and sbt |
| F66 | scala-monitor | `alloc` doesn't compile in Scala Native modules with Scala 3: "Macro code depends on object UnsafePackageCompat ... could not be loaded" | [#249](https://github.com/sake92/deder/pull/249) |
| F67 | Iskra | Tests crash with `javaHome` set to Java 17: the test runner starts a virtual thread, which needs Java 21 | [#250](https://github.com/sake92/deder/pull/250) |
| F68 | Iskra, CrateToM3U, scala-monitor | The Scala CLI import leaves out `jvm` and `buildInfo` without a warning. | [#252](https://github.com/sake92/deder/pull/252) |
| F69 | Iskra, metals-standalone-client, CrateToM3U | The Scala CLI import moves `src/test/scala/a/FooTest.scala` to `test/test/scala/a/FooTest.scala`. `test/a/FooTest.scala` would be nicer, or keeping the Maven layout as it is | [#252](https://github.com/sake92/deder/pull/252) |
| F70 | A small test project | With `javaHome` set to a JDK 8, compiling works, but `run` fails (options are passed in an `@file`, which needs Java 9), `test` fails (needs Java 17), and so does `javaVersion = "8"` together with it (`javac` 8 has no `--release`). `javaVersion = "8"` with a newer JDK works | `run` fixed in [#253](https://github.com/sake92/deder/pull/253), the tests need Java 17 |
| F71 | HikariCP | A module with `module-info.java` doesn't compile when two of its JARs have the same packages ("the unnamed module reads package javassist.util from both javassist and org.javassist"), here `org.javassist:javassist` and an older `javassist` from another dependency. Deder puts all JARs on the module path, Maven only those that the module requires | Fixed in [#256](https://github.com/sake92/deder/pull/256) |
| F72 | Tapir | The import dropped the classifier of dependencies, e.g. `("com.twitter" %% "inject-server" % "24.2.0" % Test).classifier("tests")`, so tests got the wrong JAR | Fixed in [#262](https://github.com/sake92/deder/pull/262) |
| F73 | jsoup | The JAR had no `META-INF/versions/11/module-info.class`: `module-info.java` wasn't supported in `multiReleaseSources`. Its name as a module was then `jsoup`, not `org.jsoup`, so `requires org.jsoup;` failed | [#265](https://github.com/sake92/deder/pull/265) |
| F74 | scala-parser-combinators | The POM has no `info.versionScheme` (`versionScheme := Some("early-semver")` in sbt), which sbt uses to report incompatible versions of a library. `pomSettings` has no option for it | [#266](https://github.com/sake92/deder/pull/266) |
| F75 | scala-parser-combinators, GitBucket | The import has no `developers` when the build sets them in `pomExtra` (raw XML). Maven Central requires them, Deder reports that before publishing | Open, add them by hand |
| F76 | zio-json | **The server runs out of memory when it links many Scala.js and Scala Native modules at once.** 26 links started together in a 4 GB heap | [#279](https://github.com/sake92/deder/pull/279): one link per GB of heap |
| F77 | Error Prone | No warning about `<testExcludes><exclude>`, only about `<testExclude>` | [#278](https://github.com/sake92/deder/pull/278) |
| F78 | ScalaPB | Forked tests run in the module's directory, although the build sets `Test / baseDirectory` to the root | [#280](https://github.com/sake92/deder/pull/280) |
| F79 | Pekko | **A description with line breaks makes the whole `deder.pkl` invalid** | [#283](https://github.com/sake92/deder/pull/283) |
| F80 | Tapir | 521 tests of its clients fail: sbt starts a test server for them, with its own task | The import can't read such tasks |
| F81 | Tapir | `Optional` dependencies become normal ones, so modules that depend on that module get them too. `play_server` gets Pekko 1.7.1 instead of 1.0.3, and its tests can't start | [#287](https://github.com/sake92/deder/pull/287) |
| F82 | Tapir | **One class that can't be loaded stops the tests of all modules**, with "Internal error: sttp/tapir/internal" | [#284](https://github.com/sake92/deder/pull/284) |
| F83 | JavaParser | 611 of 625 JBehave tests don't run, and their module passes: they look for their stories in the directory of the classes, where Maven copies resources. http4s has 6 tests like that | Not a bug, Deder keeps resources in their own directory. With the stories copied there by hand, all 625 pass |
| F84 | Cats Effect | **The 25 tests of `ioapp-tests` are left out, and the module has no test sources.** Its directory is `ioapp-tests/.jvm`, but the build adds `ioapp-tests/src/test/scala`, which is outside of it | [#291](https://github.com/sake92/deder/pull/291) |

The sections below are from the first try, on 2026-12-29, before most of the fixes. The Status column above is current.

### jsoup

Commit `d90d5752`, imported with 1 module and its tests. It compiles without edits. Edits needed for the tests, because of F6 and F8:

```pkl
multiReleaseSources {
  ["11"] { sources { "src/main/java11/org" } } // not src/main/java11, because of module-info.java
}
```

Without them 111 tests fail: the ones that need the Java 11 classes, and later ones in the same JVM.

| | Maven | Deder |
|---|---|---|
| Unit tests | 2648 pass | 2648 pass with #205, 2499 before |
| Clean compile, with tests | 6.8s (6.3–6.9) | 3.9s (3.3–4.2) |
| Nothing changed | 3.4s (2.8–3.6) | 0.6s |

### scala-parser-combinators

Commit `c76c27e9`, imported as 18 modules: JVM, JS and Native × Scala 2.12, 2.13 and 3, with their tests.
16 compile without edits, all of them after moving the two JUnit dependencies below the `when` blocks (F4).

| | sbt | Deder |
|---|---|---|
| JVM tests | 70 pass (only run on 2.13) | 210 pass (70 on each of 2.12, 2.13 and 3) |
| JS tests | 70 pass (2.13) | 210 pass with #206, 0 run before |
| Native tests | 70 pass (2.13) | 210 pass with #206, 0 run before |
| Clean compile of everything | 27.2s (27.0–27.3), including its startup | 28.9s (24.0–30.5) |
| Nothing changed | not measured | 0.6s |

Deder compiled without the lost `scalacOptions` (F5), so the compile times are not fully comparable.

### The rest of wave 1

Not measured for speed. No Docker, so tests that need it are skipped or fail with both.

| | Original build | Deder |
|---|---|---|
| HikariCP | 197 tests, 7 errors (Postgres, needs Docker) | not run: the tests need the generated classes (F18) |
| commons-lang | 113579 tests pass, 29 skipped | 113550 pass with #205 and 2 fail (F21). Before, 68 suites were lost to F1 |
| spring-petclinic | 80 pass, 4 skipped | 80 pass, 2 skipped, with #208 without edits |
| scalachess | passes | the tests are in the module that doesn't compile (F19) |
| Ox | passes on JVM and Native | JVM passes, Native doesn't link. 4 timing-sensitive tests failed while other test suites were running, and passed alone |

### How it was run

2026-12-29, early-access of that day (0.28.1-SNAPSHOT) for client, server and test runner, JDK 21, Maven 3.9.16, sbt 1.13.2, 10-core Mac with 16 GB.
Times are the median of 3 runs (range), one build at a time, dependencies already downloaded. Deder's server was running, Maven and sbt started anew each time.

Workaround for F7, only needed when the early-access config version isn't published: unpack `ba/sake/deder/config/` from the early-access `deder-server.jar`, and in `PklProject` use
`["deder"] = import("/path/to/ba/sake/deder/config/PklProject")`.

### Published artifacts

`publishArtifacts` compared with the original build, for scala-parser-combinators (JVM, JS and Native, each for Scala 2.12, 2.13 and 3)
and jsoup. Nothing was published. The names, the versions, the dependencies that users of the library get and the Java
version of the classes are the same. The JARs of scala-parser-combinators have the same files, for all platforms.
What differs, besides F73-F75:

- No OSGi headers in the manifest: that needs a plugin.
- jsoup's JAR has its examples, which Maven's `maven-jar-plugin` excludes, and no `META-INF/jsoup/LICENSE`.
- The sources JARs have no resources.
- The POMs have no test dependencies, `organization`, `inceptionYear` and `issueManagement`. These don't affect users.

Not tried yet: compile after a change, BSP, plugins (japicmp, MiMa), jsoup's integration tests with Failsafe's settings.

Before fixing something, check "WONT DO" in [TODO.md](TODO.md).
