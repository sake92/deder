package {{package}}

class MainSuite extends munit.FunSuite {
  test("greeting") {
    assertEquals(greeting("Deder"), "Hello, Deder!")
  }
}
