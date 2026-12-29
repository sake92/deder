package ba.sake.deder

import java.nio.file.NoSuchFileException
import ba.sake.deder.core.*

class ErrorMessagesSuite extends munit.FunSuite {

  test("file system exceptions name their class, since their message is only the path") {
    assertEquals(
      ErrorMessages.describe(new NoSuchFileException("/cache/a.pom")),
      "NoSuchFileException: /cache/a.pom"
    )
  }

  test("other exceptions keep their message") {
    assertEquals(ErrorMessages.describe(new RuntimeException("Main class not found")), "Main class not found")
  }

  test("exceptions without a message use the class name") {
    assertEquals(ErrorMessages.describe(new IllegalStateException()), "IllegalStateException")
    assertEquals(ErrorMessages.describe(new IllegalStateException(" ")), "IllegalStateException")
  }
}
