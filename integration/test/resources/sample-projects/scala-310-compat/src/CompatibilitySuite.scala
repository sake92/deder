package compatibility

class CompatibilitySuite extends munit.FunSuite {

  test("Scala 3.10 compiles and runs on the active JDK") {
    assert(Compatibility.supportedJdk)
  }

  // The test runner has its own (older) Scala library, which must not replace the project's.
  test("tests use the project's Scala library") {
    // IArray's Factory is new in the 3.10 library: NoSuchMethodError on an older one
    assertEquals(List(1, 2, 3).to(IArray).toList, List(1, 2, 3))
    assertEquals(scala.util.Properties.versionNumberString, "3.10.1")
  }
}
