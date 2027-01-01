package hello

class GreetingIntegrationTest extends munit.FunSuite {
  test("greets") {
    assertEquals(Greeting.greet("it"), "Hello, it!")
  }
}
