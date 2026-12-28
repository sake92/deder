object Old {
  @deprecated("old", "1") def option = sys.props.get("hello.option")
}

class OptionSuite extends munit.FunSuite {
  test("gets the JVM option of the plugin") {
    assertEquals(Old.option, Some("from-plugin"))
  }
  test("is not selected") {
    fail("must not run")
  }
}
