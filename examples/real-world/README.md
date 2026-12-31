# Real projects, imported

The builds that `deder import` makes for real open source projects, unedited. Only the `deder.pkl` is here: the commit of
each project is in [`real-projects.yaml`](../../scripts/real-projects.yaml), with the few edits some of them need after the import.

Every week, and for every change of the import, the [Real projects](https://github.com/sake92/deder/actions/workflows/real-projects.yaml)
workflow imports them again, checks that the build is the same as here, then compiles and tests them.

## Size and tests

Lines without blank ones and comments. The original build is every `pom.xml`, or `*.sbt` and `project/*.scala`.
The comparison is rough: a `pom.xml` also configures plugins that the import leaves out, and what a parent POM or an sbt
plugin sets isn't counted, although the imported build has it.

| Project | Build tool | Original | `deder.pkl` | Tests passed in Deder | In the original build |
|---|---|---|---|---|---|
| [spring-petclinic](spring-petclinic/deder.pkl) | Maven | 384 | 66 | 80 | 80 |
| [commons-lang](commons-lang/deder.pkl) | Maven | 1041 | 88 | 113550 | 113550 |
| [jsoup](jsoup/deder.pkl) | Maven | 604 | 69 | 2648 | 2648 |
| [Dropwizard](dropwizard/deder.pkl) | Maven | 5721 | 1997 | 2271, without 5 suites | |
| [Gson](gson/deder.pkl) | Maven | 1620 | 214 | 4980, without 1 suite and the Java modules test | |
| [Jackson Databind](jackson-databind/deder.pkl) | Maven | 320 | 72 | 6989 | |
| [Guava](guava/deder.pkl) | Maven | 3294 | 221 | 1471568 | |
| [Netty](netty/deder.pkl) | Maven | 13692 | 3853 | 26739, only of `common`, `buffer` and the codecs without a native library | |
| [scala-parser-combinators](scala-parser-combinators/deder.pkl) | sbt | 106 | 174 | 630 | 210 with one of the 3 Scala versions |
| [scalachess](scalachess/deder.pkl) | sbt | 86 | 198 | 1155 | |
| [Ox](ox/deder.pkl) | sbt | 202 | 372 | 2007, without 1 suite | 2018 |
| [lila](lila/deder.pkl) | sbt | 641 | 2224 | 606 | |
| [GitBucket](gitbucket/deder.pkl) | sbt | 306 | 107 | 292, without the suites that need Docker or the packaged web app | |

An empty cell wasn't counted. Tests that need Docker don't run on either side in spring-petclinic.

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
| scala-parser-combinators | 4 of 5 | Scala.js, Scala Native, cross-building, MiMa | OSGi |
| scalachess | 3 of 4 | JMH, scalafix, scalafmt | snapshot4s |
| Ox | 4 of 4 | Scala Native, mdoc, MiMa, assembly | |
| lila | 4 of 4 | Play routes, native packager, scalafix, scalafmt | |
| GitBucket | 5 of 7 | Twirl, scoverage, scalafmt, assembly, PGP signing | license report, WAR packaging |
| **sbt projects** | **20 of 24** | | |
| **Maven projects** | **18 of 62** | | |

## Update a build

After a change of the import, look at the new builds and commit them:

```shell
./scripts/build-jars.sh
./scripts/test-real-project.sh --update-build jsoup
```
