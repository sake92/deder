- release new prerelease
- then plugins!

## Gaps compared to Maven 4 (https://maven.apache.org/whatsnewinmaven4.html)

In priority order:

1. [ ] Publishing a BOM, for multi-module libraries
2. [ ] Java modules (JPMS): no module path support found. Wait for demand

## Gaps found by building Hardwood (https://github.com/hardwood-hq/hardwood)

Tried on 2026-12-28 with a 0.28.1-SNAPSHOT server, Hardwood commit `0c55a4d`. Inspired by
https://www.morling.dev/notes/speeding-up-a-maven-build/. All 22 modules compile and about 40,900 of 41,300 unit tests pass,
with workarounds and a patched Deder. Integration tests, native CLI build and publishing were not tried.

Clean build + unit tests, 10-core Mac, `maxTestForks = 4`: Deder 145s, without stages 109s and 129s, Maven 80s and 101s.
Few and noisy runs; 246 CLI tests still failed in Deder.
All unit tests pass since 2026-12-29 (module working directory, one JUnit launch per JVM).

In priority order:

1. [ ] Multi-release JARs: compile e.g. `src/main/java22` with its own `--release` into `META-INF/versions/22`,
   and a way to run tests against the JAR
2. [ ] Use a module of the build as an annotation processor / javac plugin (e.g. own ErrorProne checks).
   Now it must be published to a local repository first
3. [ ] Source includes/excludes: `fuzz` compiles only a few files of `core/src/test/java`
4. [ ] Resource filtering (`${project.version}`, git revision in `.properties` files), maybe as a plugin

Maven import:

- [ ] processors that are modules of the build become Maven coordinates that can't be resolved (see 2)
- [ ] a SNAPSHOT server writes a config version that isn't released (0.28.1) to `PklProject`, so the build doesn't load.
  Now there is only a warning

Possible plugins: import sorting (impsort) and Java API compatibility reports (japicmp).

## WONT DO

Already considered and rejected, don't add these again:

- All-or-nothing publishing (one Central bundle for all modules, waiting for its validation): complicates the executor and
  slows down `publish` for little benefit. In CI, run `publishLocal` for all modules before `publish`,
  see `docs/content/howtos/ci-release.md`
- `--fail-on-severity`: `-Werror` covers compiler warnings
- Maven lifecycle phases, password encryption tool, shell
- JDK management (download, toolchains): users install JDKs and point `javaHome` at them
- Script mode / single-file run (`deder run Foo.scala`, `.sc`): that would be reimplementing Scala CLI
- Import from Mill or Gradle
- A command that generates CI release workflows
- Client in Scala Native (also scalino, cosmo): its javalib has no Unix domain socket channels, `java.net.http` or
  `MessageDigest`. Reconsider if it gets them. The client stays Java + GraalVM native-image
