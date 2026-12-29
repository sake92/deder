package ba.sake.deder.deps

import coursierapi.MavenRepository
import ba.sake.deder.core.CacheStatsRegistry

class BomsSuite extends munit.FunSuite {

  private def pom(name: String, version: String, body: String, packaging: String = "jar"): String =
    s"""<project>
       |  <modelVersion>4.0.0</modelVersion>
       |  <groupId>org.example</groupId>
       |  <artifactId>$name</artifactId>
       |  <version>$version</version>
       |  <packaging>$packaging</packaging>
       |  $body
       |</project>""".stripMargin

  private def dependency(name: String, version: String): String =
    s"<dependency><groupId>org.example</groupId><artifactId>$name</artifactId><version>$version</version></dependency>"

  /** `lib` depends on `core`. The `new-bom` has version 2.0 of both, the `old-bom` 1.0. */
  private val repo = FunFixture[DependencyResolver](
    setup = { _ =>
      val dir = os.temp.dir()
      def publish(name: String, version: String, body: String, packaging: String = "jar"): Unit = {
        val versionDir = dir / "org/example" / name / version
        os.write(versionDir / s"$name-$version.pom", pom(name, version, body, packaging), createFolders = true)
        if packaging == "jar" then os.write(versionDir / s"$name-$version.jar", s"$name $version")
      }
      Seq("1.0", "2.0", "3.0").foreach { v =>
        publish("core", v, "")
        publish("lib", v, s"<dependencies>${dependency("core", v)}</dependencies>")
      }
      publish("unmanaged", "1.0", "")
      Seq("old-bom" -> "1.0", "new-bom" -> "2.0").foreach { (bom, v) =>
        val managed = dependency("core", v) + dependency("lib", v)
        publish(bom, "1.0", s"<dependencyManagement><dependencies>$managed</dependencies></dependencyManagement>", "pom")
      }
      new DependencyResolver(Seq(MavenRepository.of(dir.toNIO.toUri.toString)), CacheStatsRegistry())
    },
    teardown = _ => ()
  )

  private val oldBom = "org.example:old-bom:1.0"
  private val newBom = "org.example:new-bom:1.0"

  private def resolve(resolver: DependencyResolver, boms: Seq[String], deps: String*): Seq[String] = {
    val withBoms = Boms.applyTo(deps.map(Dependency.make(_, "3.9.0")), boms, resolver, None)
    resolver.fetchFiles(withBoms).map(_.last).sorted
  }

  repo.test("the BOM provides missing versions, also in the declaration") { resolver =>
    assertEquals(resolve(resolver, Seq(newBom), "org.example:lib"), Seq("core-2.0.jar", "lib-2.0.jar"))
    val applied = Boms.applyTo(Seq(Dependency.make("org.example:lib", "3.9.0")), Seq(newBom), resolver, None)
    assertEquals(applied.map(_.applied.version), Seq("2.0"))
  }

  repo.test("a declared version wins, transitive dependencies get the version of the BOM") { resolver =>
    assertEquals(resolve(resolver, Seq(newBom), "org.example:lib:1.0"), Seq("core-2.0.jar", "lib-1.0.jar"))
    assertEquals(resolve(resolver, Seq(newBom), "org.example:lib:3.0"), Seq("core-2.0.jar", "lib-3.0.jar"))
    assertEquals(
      resolve(resolver, Seq(newBom), "org.example:lib", "org.example:core:3.0"),
      Seq("core-3.0.jar", "lib-2.0.jar")
    )
  }

  repo.test("the first BOM wins, and the order is part of the cache key") { resolver =>
    assertEquals(resolve(resolver, Seq(oldBom, newBom), "org.example:lib:3.0"), Seq("core-1.0.jar", "lib-3.0.jar"))
    assertEquals(resolve(resolver, Seq(newBom, oldBom), "org.example:lib:3.0"), Seq("core-2.0.jar", "lib-3.0.jar"))
    assertEquals(resolve(resolver, Seq.empty, "org.example:lib:3.0"), Seq("core-3.0.jar", "lib-3.0.jar"))
  }

  repo.test("the dependency tree uses the versions of the BOM") { resolver =>
    val deps = Boms.applyTo(Seq(Dependency.make("org.example:lib:3.0", "3.9.0")), Seq(newBom), resolver, None)
    val tree = resolver.buildDepTree(deps)
    assertEquals(
      tree.allDeps.map(n => n.coordinate -> n.parents).toMap,
      Map("org.example:lib:3.0" -> Seq.empty, "org.example:core:2.0" -> Seq("org.example:lib:3.0"))
    )
  }

  repo.test("errors say which versions are missing") { resolver =>
    val unmanaged = intercept[IllegalArgumentException](
      resolve(resolver, Seq(newBom), "org.example:lib", "org.example:unmanaged", "org.example::other")
    )
    assertEquals(
      unmanaged.getMessage,
      "No version declared for `org.example:unmanaged`, `org.example:other_3`. " +
        "Not found in `bomDeps` either (org.example:new-bom:1.0), so add a version."
    )
    val noBom = intercept[IllegalArgumentException](resolve(resolver, Seq.empty, "org.example:lib"))
    assertEquals(
      noBom.getMessage,
      "No version declared for `org.example:lib`. Add a version, or a BOM that has it to `bomDeps`."
    )
    val missingBom = intercept[Exception](resolve(resolver, Seq("org.example:nope:1.0"), "org.example:lib"))
    assert(missingBom.getMessage.contains("org.example:nope:1.0"), missingBom.getMessage)
  }

  test("a BOM needs a version") {
    val e = intercept[IllegalArgumentException](Boms.coordinates(Seq("org.example:new-bom"), "3.9.0"))
    assert(e.getMessage.contains("`org.example:new-bom` in `bomDeps` has no version"), e.getMessage)
  }

  test("BOMs survive the JSON round trip, and JSON without them still parses") {
    import ba.sake.tupson.*
    val dep = Dependency.make("org.example:lib:1.0", "3.9.0").copy(boms = Seq(newBom))
    assertEquals(dep.toJson().parseJson[Dependency], dep)
    val old = """{"coursierDep":"org.example:lib:1.0","scalaVersion":"3.9.0","platform":null}"""
    assertEquals(old.parseJson[Dependency].boms, Seq.empty)
  }
}
