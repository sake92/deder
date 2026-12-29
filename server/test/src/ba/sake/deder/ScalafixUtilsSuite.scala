package ba.sake.deder

import ba.sake.deder.coretasks.*

class ScalafixUtilsSuite extends munit.FunSuite {

  // `scalaXY` entries of scalafix-interfaces.properties for Scalafix 0.14.10
  private val v0_14_10 = Map(
    "scala212" -> "2.12.21",
    "scala213" -> "2.13.18",
    "scala33" -> "3.3.9",
    "scala35" -> "3.5.2",
    "scala36" -> "3.6.4",
    "scala37" -> "3.7.4",
    "scala38" -> "3.8.4",
    "scala39" -> "3.9.0",
    "scala310" -> "3.10.0"
  )

  test("picks the exact Scala 3 minor when published") {
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.9.0", v0_14_10), "3.9.0")
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.10.1", v0_14_10), "3.10.0")
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.7.3", v0_14_10), "3.7.4")
  }

  test("falls back to the nearest older Scala 3 minor") {
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.4.3", v0_14_10), "3.3.9")
  }

  test("uses the newest Scala 3 minor for versions newer than the matrix") {
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.12.0", v0_14_10), "3.10.0")
  }

  test("uses the oldest Scala 3 minor for versions older than the matrix") {
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("3.1.3", v0_14_10), "3.3.9")
  }

  test("maps Scala 2") {
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("2.13.15", v0_14_10), "2.13.18")
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("2.12.20", v0_14_10), "2.12.21")
    assertEquals(ScalafixUtils.scalafixCliScalaVersion("2.11.12", v0_14_10), "2.13.18")
  }
}
