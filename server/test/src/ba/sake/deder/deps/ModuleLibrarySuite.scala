package ba.sake.deder.deps

class ModuleLibrarySuite extends munit.FunSuite {

  private def dep(declaration: String) = Dependency.make(declaration, "3.7.4")

  private def replaced(declarations: String*) =
    ModuleLibrary.replaceWithModules(declarations.map(dep), Seq("org.example:lib_3")).map(_.applied)

  test("the library of a module is left out, and excluded from other dependencies") {
    val result = replaced("org.example::lib:1.0.0", "org.example:lib:1.0.0", "org.other:app:1.0.0,exclude=org.foo%bar")
    assertEquals(result.map(d => s"${d.organization}:${d.name}"), Seq("org.example:lib", "org.other:app"))
    assertEquals(result.last.exclude.map(m => s"${m.organization}:${m.name}").toSet, Set("org.foo:bar", "org.example:lib_3"))
  }

  test("artifacts that a module doesn't have are kept") {
    assertEquals(replaced("org.example::lib:1.0.0,classifier=tests", "org.example::lib:1.0.0,type=zip,ext=zip").size, 2)
  }

  test("nothing changes without modules that are published") {
    val dependencies = Seq(dep("org.example::lib:1.0.0"))
    assertEquals(ModuleLibrary.replaceWithModules(dependencies, Seq.empty), dependencies)
  }
}
