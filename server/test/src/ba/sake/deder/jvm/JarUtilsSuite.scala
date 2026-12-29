package ba.sake.deder.jvm

import ba.sake.deder.DederException
import munit.FunSuite

class JarUtilsSuite extends FunSuite {

  test("parseShadeRules loads the rules") {
    val file = os.temp("rule ba.sake.tupson.** ba.sake.deder.shaded.tupson.@1\n", suffix = ".rules")
    assertEquals(JarUtils.parseShadeRules(file).size, 1)
  }

  test("parseShadeRules fails on invalid rules, naming the file") {
    val file = os.temp("bogus app.** x.@1\n", suffix = ".rules")
    val error = intercept[DederException](JarUtils.parseShadeRules(file))
    assert(error.getMessage.contains(file.toString), error.getMessage)
  }
}
