- release new prerelease
- then plugins!

## Gaps compared to Maven 4 (https://maven.apache.org/whatsnewinmaven4.html)

In priority order:

1. [ ] Maven import: keep managed versions. `dependencyManagement` is ignored, so transitive versions can change silently.
   Import it as `bomDeps` plus `forcedVersions`
2. [ ] Rerun only failed tests: `test` always runs everything (Maven has `--resume`)
3. [ ] All-or-nothing publishing: each module uploads its own Central bundle, so a failure midway can leave a partial release
4. [ ] Publishing a BOM, for multi-module libraries
5. [ ] Java modules (JPMS): no module path support found. Wait for demand

Skip: `--fail-on-severity` (`-Werror` covers compiler warnings), lifecycle phases, password encryption tool, shell.

## Gaps found by building Hardwood (https://github.com/hardwood-hq/hardwood)

Tried on 2026-12-28 with a 0.28.1-SNAPSHOT server, Hardwood commit `0c55a4d`. Inspired by
https://www.morling.dev/notes/speeding-up-a-maven-build/. All 22 modules compile and about 40,900 of 41,300 unit tests pass,
with workarounds and a patched Deder. Integration tests, native CLI build and publishing were not tried.

Clean build + unit tests, 10-core Mac, `maxTestForks = 4`: Deder 145s, without stages 109s and 129s, Maven 80s and 101s.
Few and noisy runs; 246 CLI tests still failed in Deder.

In priority order:

1. [ ] Forked tests run in the project root, Maven runs them in the module directory. Tests that read `src/test/resources/...` fail.
   Make it configurable, or change the default (can break existing builds). `-Duser.dir` is not enough: `java.io.File` ignores it
2. [ ] Run all JUnit classes of a fork in one JUnit Platform launch, now each class is a separate launch (`jupiter-interface`)
   - `@Isolated` has no effect across classes, so `testParallelism > 1` is not safe for such tests
   - then one JVM with several threads is possible, instead of many JVMs. Probably faster (less repeated JIT), not measured
   - [ ] `System.out` set by a test helper once per JVM is lost in the next class: `SuiteOutputCapture.startSuite` resets it,
     and so does `OutputCapture` in `jupiter-interface`
3. [ ] Multi-release JARs: compile e.g. `src/main/java22` with its own `--release` into `META-INF/versions/22`,
   and a way to run tests against the JAR
4. [ ] Use a module of the build as an annotation processor / javac plugin (e.g. own ErrorProne checks).
   Now it must be published to a local repository first
5. [ ] Source includes/excludes: `fuzz` compiles only a few files of `core/src/test/java`
6. [ ] Resource filtering (`${project.version}`, git revision in `.properties` files), maybe as a plugin
7. [ ] `javadocJar` doesn't pass `--add-exports` from `javacOptions`, so `publishLocal` fails for modules that use JDK internals

Maven import:

- [ ] `javaVersion` is taken from any `maven-compiler-plugin` execution: `core` got 22 from `compile-java22` instead of 21
- [ ] Surefire `systemPropertyVariables` are dropped without a warning, add them to `jvmOptions` as `-D`
- [ ] processors that are modules of the build become Maven coordinates that can't be resolved (see 4)
- [ ] `javaVersion` together with `--add-exports` of JDK modules doesn't compile (`--release` forbids it): use `-source`/`-target`
- [ ] `argLine` with `@file` becomes an absolute path of this machine
- [ ] a SNAPSHOT server writes a config version that isn't released (0.28.1) to `PklProject`, so the build doesn't load.
  Now there is only a warning

Possible plugins: import sorting (impsort) and Java API compatibility reports (japicmp).
