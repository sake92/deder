
## Waiting for demand

- Java modules (JPMS): run tests as modules (`--patch-module`), `run` with a module path
- Opt-in parallel javac for big Java modules, like [Compilateral](https://github.com/moditect/compilateral): Turbine
  extracts the signatures of all sources, then several javac instances compile them in parallel. A prototype made clean
  compiles with a warm server faster (10-core M1 Pro): Guava 3.1 s → 2.3 s, Lucene 3.4 s → 2.3 s, `trino-main` (2,721
  files) 8.8 s → 5.2 s. Probably no help for incremental compiles, which are usually only a few files. Problems: needs
  JDK 24+ and javac internals (`--add-opens`), and must work with Zinc's class file manager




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
