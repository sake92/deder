package {{package}}

class GreetingSuite extends munit.FunSuite {
  test("greeting") {
    assertEquals(Greeting("Deder"), "Hello, Deder!")
  }
}
