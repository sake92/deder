package ba.sake.deder.deps

import coursierapi.MavenRepository
import ba.sake.deder.core.CacheStatsRegistry

class ForcedVersionsSuite extends munit.FunSuite {

  private def dependency(name: String, version: String): String =
    s"<dependency><groupId>org.example</groupId><artifactId>$name</artifactId><version>$version</version></dependency>"

  /** `lib` depends on the `core` of the same version. The `bom` has version 2.0 of both. */
  private val repo = FunFixture[DependencyResolver](
    setup = { _ =>
      val dir = os.temp.dir()
      def publish(name: String, version: String, body: String, packaging: String = "jar"): Unit = {
        val versionDir = dir / "org/example" / name / version
        val pom =
          s"""<project>
             |  <modelVersion>4.0.0</modelVersion>
             |  <groupId>org.example</groupId>
             |  <artifactId>$name</artifactId>
             |  <version>$version</version>
             |  <packaging>$packaging</packaging>
             |  $body
             |</project>""".stripMargin
        os.write(versionDir / s"$name-$version.pom", pom, createFolders = true)
        if packaging == "jar" then os.write(versionDir / s"$name-$version.jar", s"$name $version")
      }
      Seq("1.0", "2.0", "3.0").foreach { v =>
        publish("core", v, "")
        publish("lib", v, s"<dependencies>${dependency("core", v)}</dependencies>")
      }
      val managed = dependency("core", "2.0") + dependency("lib", "2.0")
      publish("bom", "1.0", s"<dependencyManagement><dependencies>$managed</dependencies></dependencyManagement>", "pom")
      new DependencyResolver(Seq(MavenRepository.of(dir.toNIO.toUri.toString)), CacheStatsRegistry())
    },
    teardown = _ => ()
  )

  private val bom = "org.example:bom:1.0"

  private def applied(resolver: DependencyResolver, boms: Seq[String], forced: Seq[String], deps: String*) =
    Boms.applyTo(ForcedVersions.applyTo(deps.map(Dependency.make(_, "3.9.0")), forced), boms, resolver, None)

  private def resolve(resolver: DependencyResolver, boms: Seq[String], forced: Seq[String], deps: String*) =
    resolver.fetchFiles(applied(resolver, boms, forced, deps*)).map(_.last).sorted

  repo.test("wins over transitive versions, newer or older, and is part of the cache key") { resolver =>
    val lib = "org.example:lib:2.0"
    assertEquals(resolve(resolver, Nil, Nil, lib), Seq("core-2.0.jar", "lib-2.0.jar"))
    assertEquals(resolve(resolver, Nil, Seq("org.example:core:3.0"), lib), Seq("core-3.0.jar", "lib-2.0.jar"))
    assertEquals(resolve(resolver, Nil, Seq("org.example:core:1.0"), lib), Seq("core-1.0.jar", "lib-2.0.jar"))
  }

  repo.test("wins over BOMs and declared versions, also in the declaration") { resolver =>
    val forced = Seq("org.example:lib:1.0", "org.example:core:3.0")
    assertEquals(
      resolve(resolver, Seq(bom), forced, "org.example:lib:2.0", "org.example:core:2.0"),
      Seq("core-3.0.jar", "lib-1.0.jar")
    )
    // `lib` has no declared version
    assertEquals(applied(resolver, Seq(bom), forced, "org.example:lib").map(_.applied.version), Seq("1.0"))
    assertEquals(applied(resolver, Nil, forced, "org.example:lib").map(_.applied.version), Seq("1.0"))
  }

  repo.test("doesn't add the library") { resolver =>
    assertEquals(resolve(resolver, Nil, Seq("org.example:lib:1.0"), "org.example:core:2.0"), Seq("core-2.0.jar"))
  }

  repo.test("libraries that modules of the build replace are left out, also when another library needs them") { resolver =>
    val dependencies = applied(resolver, Nil, Seq("org.example:lib:3.0"), "org.example:lib:2.0", "org.example:core:1.0")
    val replaced = Seq("org.example:core", "org.example:other")
    assertEquals(resolver.fetchFiles(dependencies, replacedLibraries = replaced).map(_.last), Seq("lib-3.0.jar"))
    assertEquals(
      resolver.buildDepTree(dependencies, replacedLibraries = replaced).allDeps.map(_.coordinate),
      Seq("org.example:lib:3.0")
    )
    // not from the cache of the resolution above
    assertEquals(resolver.fetchFiles(dependencies).map(_.last).toSet, Set("lib-3.0.jar", "core-3.0.jar"))
  }

  repo.test("the dependency tree uses the forced versions") { resolver =>
    val tree = resolver.buildDepTree(applied(resolver, Nil, Seq("org.example:core:3.0"), "org.example:lib:2.0"))
    assertEquals(
      tree.allDeps.map(n => n.coordinate -> n.parents).toMap,
      Map("org.example:lib:2.0" -> Seq.empty, "org.example:core:3.0" -> Seq("org.example:lib:2.0"))
    )
  }

  test("coordinates get the Scala and platform suffix, and the last version of a library wins") {
    val declarations = Seq("org.example::a::1.0", "org.example:b:1.0", "org.example::a::2.0")
    assertEquals(
      ForcedVersions.coordinates(declarations, "3.9.0", Some("sjs1")),
      Seq("org.example:b:1.0", "org.example:a_sjs1_3:2.0")
    )
  }

  test("only a version can be declared, and it is required") {
    def error(declaration: String) =
      intercept[IllegalArgumentException](ForcedVersions.coordinates(Seq(declaration), "3.9.0", None)).getMessage
    assert(error("org.example:core").contains("`org.example:core` in `forcedVersions` has no version"))
    assert(error("org.example:core:1.0,exclude=org.foo%bar").contains("can only have a version"))
    assert(error("org.example:core:1.0,classifier=x").contains("can only have a version"))
  }

  test("forced versions survive the JSON round trip, and JSON without them still parses") {
    import ba.sake.tupson.*
    val dep = Dependency.make("org.example:lib:1.0", "3.9.0").copy(forcedVersions = Seq("org.example:core:3.0"))
    assertEquals(dep.toJson().parseJson[Dependency], dep)
    val old = """{"coursierDep":"org.example:lib:1.0","scalaVersion":"3.9.0","platform":null}"""
    assertEquals(old.parseJson[Dependency].forcedVersions, Seq.empty)
  }
}
