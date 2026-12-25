package ba.sake.deder.bsp

import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.*
import com.google.gson.JsonParser

class BspSelectionsSuite extends munit.FunSuite {

  private val a = BuildTargetIdentifier("file:///p/#a")
  private val b = BuildTargetIdentifier("file:///p/#b")

  private def tests(kind: String, json: String): BspSelections.Tests = {
    val params = TestParams(List(a, b).asJava)
    params.setDataKind(kind)
    params.setData(JsonParser.parseString(json))
    BspSelections.tests(params)
  }

  test("all tests run when the client chose none") {
    val none = BspSelections.tests(TestParams(List(a).asJava))
    assertEquals(none.selectorsFor(a), Some(Seq.empty))
    assertEquals(tests("scala-test", """{"testClasses": []}""").selectorsFor(a), Some(Seq.empty))
  }

  test("chosen classes are selected only in their target") {
    val chosen = tests("scala-test", """{"testClasses": [{"target": {"uri": "file:///p/#a"}, "classes": ["x.A", "x.B"]}]}""")
    assertEquals(chosen.selectorsFor(a), Some(Seq("x.A", "x.B")))
    assertEquals(chosen.selectorsFor(b), None)
  }

  test("suites and single tests are selected") {
    assertEquals(tests("scala-test-suites", """["x.A"]""").selectorsFor(b), Some(Seq("x.A")))
    val selection = """{"suites": [{"className": "x.A", "tests": ["one", "two"]}, {"className": "x.B", "tests": []}]}"""
    assertEquals(tests("scala-test-suites-selection", selection).selectorsFor(a), Some(Seq("x.A#one", "x.A#two", "x.B")))
  }

  test("main class with its arguments, JVM options and environment") {
    val params = RunParams(a)
    assertEquals(BspSelections.mainClass(params), None)
    params.setDataKind("scala-main-class")
    params.setData(
      JsonParser.parseString(
        """{"class": "x.Main", "arguments": ["1"], "jvmOptions": ["-Da=b"], "environmentVariables": ["K=v=w"]}"""
      )
    )
    assertEquals(
      BspSelections.mainClass(params),
      Some(BspSelections.MainClass("x.Main", Seq("1"), Seq("-Da=b"), Map("K" -> "v=w")))
    )
  }
}
