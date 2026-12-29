package ba.sake.deder.scalajs

import ba.sake.deder.core.DederException
import ScalaJsWorkerLoader.{baselineVersion, toolVersionFor}

class ScalaJsWorkerLoaderSuite extends munit.FunSuite {

  test("older 1.x versions are linked with the baseline linker") {
    assertEquals(toolVersionFor("1.16.0"), baselineVersion)
  }

  test("baseline and newer 1.x versions use their own linker") {
    assertEquals(toolVersionFor(baselineVersion), baselineVersion)
    assertEquals(toolVersionFor("1.99.0"), "1.99.0")
  }

  test("other major versions are rejected") {
    val e = intercept[DederException](toolVersionFor("2.0.0"))
    assert(e.getMessage.contains("1.x"), e.getMessage)
  }
}
