package ba.sake.deder.scalanative

import ba.sake.deder.DederException
import ScalaNativeWorkerLoader.{BaselineToolsVersion, toolsVersionFor}

class ScalaNativeWorkerLoaderSuite extends munit.FunSuite {

  test("older 0.5.x versions are linked with the baseline tools") {
    assertEquals(toolsVersionFor("0.5.0"), BaselineToolsVersion)
    assertEquals(toolsVersionFor("0.5.10"), BaselineToolsVersion)
  }

  test("baseline and newer 0.5.x versions use their own tools") {
    assertEquals(toolsVersionFor(BaselineToolsVersion), BaselineToolsVersion)
    assertEquals(toolsVersionFor("0.5.99"), "0.5.99")
    assertEquals(toolsVersionFor("0.5.99-RC1"), "0.5.99-RC1")
  }

  test("other binary versions are rejected") {
    val e = intercept[DederException](toolsVersionFor("0.6.0"))
    assert(e.getMessage.contains("0.5.x"), e.getMessage)
    intercept[DederException](toolsVersionFor("0.4.17"))
  }
}
