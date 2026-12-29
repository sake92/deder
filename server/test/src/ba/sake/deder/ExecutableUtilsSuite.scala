package ba.sake.deder

import ba.sake.deder.core.*

class ExecutableUtilsSuite extends munit.FunSuite {

  test("findOnPath finds an executable on PATH") {
    val found = ExecutableUtils.findOnPath(if scala.util.Properties.isWin then "cmd" else "sh")
    assert(found.isDefined, "expected a shell on PATH")
  }

  test("findOnPath returns None for a missing executable") {
    assertEquals(ExecutableUtils.findOnPath("deder-surely-not-installed-xyz"), None)
  }
}
