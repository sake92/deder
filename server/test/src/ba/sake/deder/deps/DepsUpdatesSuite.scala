package ba.sake.deder.deps

class DepsUpdatesSuite extends munit.FunSuite {

  test("skips versions that can't be compared or bumped") {
    assert(DepsUpdates.isCheckable("org:lib:1.0.0", "1.0.0"))
    assert(!DepsUpdates.isCheckable("org:lib:1.0.0,url=https://example.com/lib.jar", "1.0.0"))
    Seq("[1.0,2.0)", "(,2.0]", "latest.release", "1.0.+", "master", "")
      .foreach(v => assert(!DepsUpdates.isCheckable(s"org:lib:$v", v), v))
  }

  test("labels declarations without their version and attributes") {
    val dep = Dependency.make("com.lihaoyi::os-lib:0.11.4,exclude=org.example%foo", "3.7.4")
    val declared = DepsUpdates.Declared("com.lihaoyi::os-lib:0.11.4,exclude=org.example%foo", dep)
    assertEquals(declared, DepsUpdates.Declared("com.lihaoyi::os-lib", "com.lihaoyi", "os-lib_3", "0.11.4"))
    val jsDep = Dependency.make("org.scala-js::scalajs-dom::2.2.0", "3.7.4", Some("sjs1"))
    assertEquals(
      DepsUpdates.Declared("org.scala-js::scalajs-dom::2.2.0", jsDep),
      DepsUpdates.Declared("org.scala-js::scalajs-dom", "org.scala-js", "scalajs-dom_sjs1_3", "2.2.0")
    )
  }

  test("a failed lookup becomes a warning, the other dependencies are still checked") {
    val declared = Seq(
      DepsUpdates.Declared("org:ok", "org", "ok", "1.0.0"),
      DepsUpdates.Declared("org:missing", "org", "missing", "1.0.0")
    )
    val (updates, warnings) = DepsUpdates.find(
      "app",
      declared,
      (_, name) => if name == "ok" then Seq("1.0.0", "1.0.1") else throw RuntimeException("no repository lists any versions")
    )
    assertEquals(updates.updates.map(u => u.name -> u.updates.patch), Seq("org:ok" -> Some("1.0.1")))
    assertEquals(warnings, Seq("Could not list versions of `org:missing`: no repository lists any versions"))
  }
}
