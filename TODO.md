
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
- changing a plugin's `config` in `deder.pkl` does not reach the plugin until the server restarts (seen with openapi4s: a new `basePackage` was ignored); reload plugins when their config changes

# Caching
- harden the abstraction
- polish the docs
- `assemblyDeps` (`publish/PublishTasks.scala`) is cached by dependency coordinates only, so a changed SNAPSHOT (or republished local `.m2`) JAR keeps the old `deps.jar`: the assembly is stale while compile (uncached `compileClasspath`) sees the new JAR. Broke CI when `.deder/out` was restored from an older commit (server JAR without ekser's `RpcRoutes`); CI no longer reuses `.deder/out`. Fix: make it depend on the resolved JARs' contents (e.g. an uncached task returning the fetched paths, content-hashed), then consider restoring the CI output cache
- SNAPSHOT deps use coursier's default 24h TTL, so a restored/old coursier cache serves stale SNAPSHOT JARs (CI sets `COURSIER_TTL=0s`); consider a short TTL for SNAPSHOTs in `DependencyResolver`

## Packaging, publishing
- test if user/pass works for other rpos: nexus etc
- publish for github packages etc

## Bugs
