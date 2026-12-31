- release new prerelease
- then plugins!

## Waiting for demand

- Java modules (JPMS): run tests as modules (`--patch-module`), `run` with a module path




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
- Running only the tests affected by a change (like Mill's `selective.run`, or `--affected-since <git ref>`)
- A command that generates CI release workflows
- Client in Scala Native (also scalino, cosmo): its javalib has no Unix domain socket channels, `java.net.http` or
  `MessageDigest`. Reconsider if it gets them. The client stays Java + GraalVM native-image
