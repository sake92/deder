
- show scala/scalanative/scalajs version in modules list
- add howtos for shell completions


# Misc

- publish pkl configs as proper Pkl modules, good for offline/caching
- init like giter8, autoimport from sbt? maybe a separate "tool" CLI APP, noice
- import from scala-cli
- import from other maven effective POM etc
- import from other mill
- import from other gradle
- sbt-updates for deps
- local/unmanaged jars: `jars: Listing<String>` on JavaModule, added to compileClasspath (hash jar contents, not just paths); today `,url=file:///...` in deps is dropped by dependency-interface `toCs`
- report core/build issues to metals: e.g. when dep doesnt exist
- run pkldoc on each tag, and publish to ghpages https://pkl-lang.org/main/current/pkl-doc/index.html



## Plugins

# Caching
- harden the abstraction
- polish the docs

## Packaging, publishing
- test if user/pass works for other rpos: nexus etc
- publish for github packages etc

## Bugs

A deder bug you'll probably want to fix: after the rename, the Native link failed with "Unreachable symbols found" and no names. The cause was 141 stale .nir files in .deder/out, from the renamed and deleted test classes, mostly RouteSpecTest$$Lambda$N.nir. Incremental compilation removed the old classes but not their lambda files, and the Native linker loaded them. I deleted them by hand, and Native passed after that. The bug should hit any rename or deletion of a class with lambdas in a Native module.
