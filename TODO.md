
# Misc

- publish pkl configs as proper Pkl packages (planned for v1.0.0), good for offline/caching
- import from scala-cli
- import from other maven effective POM etc
- import from other mill
- import from other gradle
- report core/build issues to metals: e.g. when dep doesnt exist
- run pkldoc on each tag, and publish to ghpages https://pkl-lang.org/main/current/pkl-doc/index.html


# Caching
- harden the abstraction
- polish the docs
- consider restoring the CI `.deder/out` cache, now that cached tasks see changed dependency JARs (keep `COURSIER_TTL=0s`)

## Packaging, publishing
- test if user/pass works for other rpos: nexus etc
- publish for github packages etc

## Bugs
Found smoke-testing early-access (19c151ae) on 2026-12-20:
- compiling `client` warns "Could not determine source for class ...JsonAdapter" six times, for avaje-jsonb generated classes
