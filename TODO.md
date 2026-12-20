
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
- consider restoring the CI `.deder/out` cache, now that cached tasks see changed dependency JARs (keep `COURSIER_TTL=0s`)
- SNAPSHOT deps use coursier's default 24h TTL, so a restored/old coursier cache serves stale SNAPSHOT JARs (CI sets `COURSIER_TTL=0s`); consider a short TTL for SNAPSHOTs in `DependencyResolver`

## Packaging, publishing
- test if user/pass works for other rpos: nexus etc
- publish for github packages etc

## Bugs
Found smoke-testing early-access (19c151ae) on 2026-12-20:
- a tool from an older schema's `tools` default replaces the built-in one: with `amends ".../v0.24.0/..."` and `version=early-access`, `deder tool tui` runs the old `deder-tui-dashboard:0.4.0`, which polls `http://localhost:9292` and shows only "HTTP poll failed: Nonzero exit value: 7". Gone once deder.pkl amends v0.25.0; maybe warn when a configured tool shadows a built-in
- webui with its port taken: prints "Deder web dashboard: http://..." and then a raw `BindException` stack trace; bind first, then print the URL or a one-line error
- webui after `deder shutdown`: answers HTTP 500 with `DederToolingException` stack traces for a few seconds before "Deder server stopped, stopping the web dashboard."; its log is colored even with `NO_COLOR=1`
- a cancelled request's summary says "🔴 COMPILE FAILED" (the outcome error does say cancelled); `RequestState` has no cancelled state
- TUI: Modules tab columns break on long ids (`integration-test-support`); tab bar is cut after `[3] 👁` (emoji/variation-selector width, check in a real terminal)
- `depsTree` draws `└──` for every direct dependency instead of `├──` for all but the last; `clean` prints "Cleaned 1 tasks"
- compiling `client` warns "Could not determine source for class ...JsonAdapter" six times, for avaje-jsonb generated classes
- `PgpSignerSuite` without `gpg` installed: test is skipped correctly, but os-lib shutdown-hook threads print uncaught `IOException: Cannot run program "gpg"`
