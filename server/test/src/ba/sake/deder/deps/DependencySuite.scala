package ba.sake.deder.deps

class DependencySuite extends munit.FunSuite {

  test("rejects `,url=`, which coursier's Java API would drop silently") {
    val e = intercept[IllegalArgumentException] {
      Dependency.make("org.example:lib:1.0.0,url=https://example.com/lib.jar", "3.7.4")
    }
    assert(e.getMessage.contains("`,url=` in dependency 'org.example:lib:1.0.0,url=https://example.com/lib.jar' is not supported"))
    assert(e.getMessage.contains("`jars`"))
  }

  test("keeps the attributes it can pass on") {
    val dep = Dependency.make("org.example:lib:1.0.0,exclude=org.foo%bar,intransitive", "3.7.4")
    assertEquals(dep.applied.module.name, "lib")
  }

  test("exclude adds to the exclusions already declared") {
    val dep = Dependency.make("org.example:lib:1.0.0,exclude=org.foo%bar", "3.9.0").exclude(dependency.Module("org.baz", "qux"))
    assertEquals(
      dep.applied.exclude.toSeq.map(m => s"${m.organization}:${m.name}").sorted,
      Seq("org.baz:qux", "org.foo:bar")
    )
  }
}
