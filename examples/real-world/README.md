# Real projects, imported

The builds that `deder import` makes for real open source projects, unedited. Only the `deder.pkl` is here: the commit of
each project is in [`real-projects.yaml`](../../scripts/real-projects.yaml), with the few edits some of them need after the import.

Cats Effect is not run anymore, because it takes too long: its build and numbers here are from the last run.

Every week, and for every change of the import, the [Real projects](https://github.com/sake92/deder/actions/workflows/real-projects.yaml)
workflow imports them again, checks that the build is the same as here, then compiles and tests them.

## Size

Lines without blank ones and comments. The original build is every `pom.xml`, or `*.sbt` and `project/*.scala`.
The comparison is rough: a `pom.xml` also configures plugins that the import leaves out, and what a parent POM or an sbt
plugin sets isn't counted, although the imported build has it.

| Project | Build tool | Original | `deder.pkl` |
|---|---|---|---|
| [spring-petclinic](spring-petclinic/deder.pkl) | Maven | 384 | 66 |
| [commons-lang](commons-lang/deder.pkl) | Maven | 1041 | 88 |
| [jsoup](jsoup/deder.pkl) | Maven | 604 | 69 |
| [Dropwizard](dropwizard/deder.pkl) | Maven | 5721 | 1997 |
| [Gson](gson/deder.pkl) | Maven | 1620 | 214 |
| [Jackson Databind](jackson-databind/deder.pkl) | Maven | 320 | 73 |
| [Guava](guava/deder.pkl) | Maven | 3294 | 221 |
| [Netty](netty/deder.pkl) | Maven | 13692 | 3853 |
| [JavaParser](javaparser/deder.pkl) | Maven | 1163 | 204 |
| [scala-parser-combinators](scala-parser-combinators/deder.pkl) | sbt | 106 | 174 |
| [scalachess](scalachess/deder.pkl) | sbt | 86 | 198 |
| [Ox](ox/deder.pkl) | sbt | 202 | 372 |
| [lila](lila/deder.pkl) | sbt | 641 | 2224 |
| [Pekko](pekko/deder.pkl) | sbt | 3808 | 5073 |
| [GitBucket](gitbucket/deder.pkl) | sbt | 306 | 107 |
| [Cats Effect](cats-effect/deder.pkl) | sbt | 1223 | 1965 |

## Tests

How many tests pass in Deder, and in the original build on the same commit, both on Linux with JDK 25.

| Project | In Deder | In the original build | % | Missing in Deder |
|---|---|---|---|---|
| spring-petclinic | 80 | 84 | 95.2% | 2 suites that need Docker |
| commons-lang | 120123 | 120123 | 100% | |
| jsoup | 2648 | 2648 | 100% | |
| Dropwizard | 2289 | 2301 | 99.5% | 2 suites: one is sensitive to timing, one needs an agent from the local Maven repository |
| Gson | 4980 | 5011 | 99.4% | a suite that Maven runs twice, with other JVM options; the Java modules test; the suite that needs ProGuard |
| Jackson Databind | 6989 | 7906 | 88.4% | `CLHMTestlibTests`: 925 JUnit 3 tests, which the import doesn't set up in a JUnit 5 project |
| Guava | 1474876 | 1474321 | 100% | 4 nested classes with 6 tests, Deder runs JUnit 4 ones only as a part of their outer class |
| Netty | 26739 | 54267 | 49.3% | 11942 tests are `netty-buffer` run a second time with other JVM options; the rest are modules that test sockets, native libraries or JARs. In the modules that Deder tests, all pass |
| JavaParser | 6502 | 7055 | 92.2% | 611 JBehave tests, which look for their stories next to the classes, but Deder keeps resources in their own directory; 8 suites that need Maven's directories. Deder also runs some tests that Maven doesn't |
| scala-parser-combinators | 630 | 630 | 100% | |
| scalachess | 1155 | 1155 | 100% | |
| Ox | 1974 | 2018 | 97.8% | 3 suites that are sensitive to timing |
| lila | 606 | 606 | 100% | |
| Pekko | 2188 | not counted | | only the tests of `actor-tests` run, on Scala 2.13, without a suite that needs Docker. All modules are compiled |
| GitBucket | 292 | 440 | 66.4% | suites that need Docker or the packaged web app |
| Cats Effect | 4700 | 4725 | 99.5% | the 25 tests of `ioapp-tests`, which need the classpath of another module in a system property. Only the JVM tests on Scala 3 run, all modules are compiled |

The suites and modules that are left out on purpose, and why, are in `real-projects.yaml`. Maven can run the same tests more
than once with other options, and the import sets up only the first run. In a few projects Deder also runs some tests
that the original build doesn't, e.g. 8 in Jackson Databind, whose class name Maven doesn't recognize as a test,
and 14 classes in Guava that its POM excludes.

To count the tests of an original build again, e.g. after changing its `commit`, start the
[Original tests](https://github.com/sake92/deder/actions/workflows/original-tests.yaml) workflow, or run:

```shell
ruby scripts/count-original-tests.rb jsoup
```

## Plugins

What the build files use besides compiling, testing, packaging a JAR and publishing. Plugins of parent POMs and plugins
that only share settings aren't counted. "Yes" means that Deder has it, built in or as an
[official plugin](https://sake92.github.io/deder-plugins/), not that it was tried on that project.

The import sets up Scala.js, Scala Native and cross-building. **The other plugins have to be added by hand.**

| Project | Has | Yes | No |
|---|---|---|---|
| spring-petclinic | 4 of 9 | Spring Boot, GraalVM native image, JaCoCo, build info | Checkstyle, Spring Java Format, CycloneDX, Enforcer, libsass |
| commons-lang | 1 of 5 | license headers (RAT) | Checkstyle, PMD, SpotBugs, source and binary archives |
| jsoup | 1 of 3 | japicmp | Animal Sniffer, OSGi |
| Dropwizard | 2 of 10 | JaCoCo, shading | Enforcer, CycloneDX, Coveralls, Sonar, Sphinx, PGP verification, archetypes, Invoker |
| Gson | 5 of 12 | Protobuf, japicmp, shading, GraalVM native image, `module-info.java` (ModiTect) | OSGi, ProGuard, Animal Sniffer, Roseau, Spotless, Enforcer, source templates |
| Jackson Databind | 1 of 6 | JaCoCo | Animal Sniffer, CycloneDX, Enforcer, Gradle module metadata, text replacement |
| Guava | 1 of 4 | `module-info.java` | Animal Sniffer, OSGi, GWT |
| Netty | 3 of 13 | JaCoCo, shading, GraalVM native image | native C code, generated `module-info`, OSGi, Checkstyle, Enforcer, Revapi, Forbidden APIs, duplicate finder, protocol test suites, Groovy scripts |
| JavaParser | 1 of 6 | JaCoCo | JavaCC, OSGi, Checkstyle, Spotless, source templates |
| scala-parser-combinators | 4 of 5 | Scala.js, Scala Native, cross-building, MiMa | OSGi |
| scalachess | 3 of 4 | JMH, scalafix, scalafmt | snapshot4s |
| Ox | 4 of 4 | Scala Native, mdoc, MiMa, assembly | |
| lila | 4 of 4 | Play routes, native packager, scalafix, scalafmt | |
| Pekko | 8 of 17 | JMH, scalafix, scalafmt, Java formatter, license headers, MiMa, assembly, API docs of all modules | OSGi, Paradox, Boilerplate, multi-JVM tests, license report, SBOM, BOM, source archives, dependency check (`sbt-depend-walker`) |
| GitBucket | 5 of 7 | Twirl, scoverage, scalafmt, assembly, PGP signing | license report, WAR packaging |
| Cats Effect | 12 of 13 | Scala.js, Scala Native, cross-building, MiMa, JMH, mdoc, build info, license headers, scalafix, scalafmt, Java formatter, GraalVM native image | tests in browsers (Selenium) |
| **sbt projects** | **40 of 54** | | |
| **Maven projects** | **19 of 68** | | |

## Update a build

After a change of the import, look at the new builds and commit them:

```shell
./scripts/build-jars.sh
./scripts/test-real-project.sh --update-build jsoup
```
