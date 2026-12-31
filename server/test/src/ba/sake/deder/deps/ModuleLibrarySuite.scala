package ba.sake.deder.deps

class ModuleLibrarySuite extends munit.FunSuite {

  private def without(declarations: String*) =
    ModuleLibrary
      .without(declarations.map(Dependency.make(_, "3.7.4")), Seq("org.example:lib_3"))
      .map(d => s"${d.applied.organization}:${d.applied.name}")

  test("the library of a module is left out") {
    assertEquals(
      without("org.example::lib:1.0.0", "org.example:lib:1.0.0", "org.other::lib:1.0.0"),
      Seq("org.example:lib", "org.other:lib_3")
    )
  }

  test("artifacts that a module doesn't have are kept") {
    assertEquals(without("org.example::lib:1.0.0,classifier=tests", "org.example::lib:1.0.0,type=zip,ext=zip").size, 2)
  }
}
