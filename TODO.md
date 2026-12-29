- release new prerelease
- then plugins!

## Waiting for demand

- Java modules (JPMS): no module path support found
- Source includes/excludes: Hardwood's `fuzz` compiles only a few files of `core/src/test/java`

## Building Hardwood (https://github.com/hardwood-hq/hardwood)

Done on 2026-12-29, Hardwood `f93d6779`: all modules compile, unit, integration and native CLI tests pass, `publishLocal` works.
The build is the `deder-build` branch of https://github.com/sake92/hardwood, timings are in its `DEDER.md`.

- [ ] when the next version is released: use the published Pkl packages of Deder and `deder-japicmp` there, instead of local paths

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
