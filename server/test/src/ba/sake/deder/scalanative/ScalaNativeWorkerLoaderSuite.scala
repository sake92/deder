package ba.sake.deder.scalanative

import ba.sake.deder.core.DederException
import ScalaNativeWorkerLoader.{baselineVersion, toolVersionFor}

class ScalaNativeWorkerLoaderSuite extends munit.FunSuite {

  test("older 0.5.x versions are linked with their own tools (linker must match nativelib)") {
    assertEquals(toolVersionFor("0.5.0"), "0.5.0")
    assertEquals(toolVersionFor("0.5.10"), "0.5.10")
  }

  test("baseline and newer 0.5.x versions use their own tools") {
    assertEquals(toolVersionFor(baselineVersion), baselineVersion)
    assertEquals(toolVersionFor("0.5.99"), "0.5.99")
    assertEquals(toolVersionFor("0.5.99-RC1"), "0.5.99-RC1")
  }

  test("other binary versions are rejected") {
    val e = intercept[DederException](toolVersionFor("0.6.0"))
    assert(e.getMessage.contains("0.5.x"), e.getMessage)
    intercept[DederException](toolVersionFor("0.4.17"))
  }
}
