package ba.sake.deder.zinc

class NirFilesSuite extends munit.FunSuite {

  private def setup(files: String*): os.Path = {
    val dir = os.temp.dir()
    files.foreach(f => os.write(dir / f, ""))
    dir
  }

  private def associated(dir: os.Path, classFile: String): Set[String] =
    NirFiles.associatedFiles((dir / classFile).toNIO).map(_.getFileName.toString).toSet

  test("class has its .nir and its own lambda .nir files associated") {
    val dir = setup(
      "Foo.class", "Foo.nir",
      "Foo$.class", "Foo$.nir", "Foo$$$Lambda$1.nir", "Foo$$$Lambda$2.nir",
      "Foo2.nir", "Foo2$$$Lambda$1.nir"
    )
    assertEquals(associated(dir, "Foo.class"), Set("Foo.nir"))
    assertEquals(associated(dir, "Foo$.class"), Set("Foo$.nir", "Foo$$$Lambda$1.nir", "Foo$$$Lambda$2.nir"))
  }

  test("reflective instantiation stub .nir is associated with its class") {
    val dir = setup("FooSuite.class", "FooSuite.nir", "FooSuite$scalanative$ReflectivelyInstantiate$.nir")
    assertEquals(associated(dir, "FooSuite.class"), Set("FooSuite.nir", "FooSuite$scalanative$ReflectivelyInstantiate$.nir"))
  }

  test("non-lambda look-alikes are not associated") {
    val dir = setup("Foo.class", "Foo.nir", "Foo$$Lambda$x.nir", "Foo$$Lambda$1.class", "Foo$$Lambda$12.nir")
    assertEquals(associated(dir, "Foo.class"), Set("Foo.nir", "Foo$$Lambda$12.nir"))
  }

  test("JVM-only class (no .nir) has no associated files") {
    val dir = setup("Foo.class", "Foo$$Lambda$1.nir")
    assertEquals(associated(dir, "Foo.class"), Set.empty[String])
  }
}
