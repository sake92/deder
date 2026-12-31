package ba.sake.deder.core

class PipeliningSuite extends munit.FunSuite {

  private val scalaFile = DederPath("a/src/A.scala")

  test("only Scala versions with early output are supported") {
    val versions = Seq("3.10.1", "3.5.0", "3.9.0-RC1", "2.13.18", "2.12.21", "3.4.3", "3.3.7", "2.12.12", "2.11.12")
    assertEquals(
      versions.filter(Pipelining.isSupported(_, Seq(scalaFile))),
      Seq("3.10.1", "3.5.0", "3.9.0-RC1", "2.13.18", "2.12.21")
    )
  }

  test("a module with a Java source is not supported") {
    assert(!Pipelining.isSupported("3.9.0", Seq(scalaFile, DederPath("a/src/B.java"))))
  }

  test("early output is only used by the same binary version") {
    assert(Pipelining.isCompatible("3.7.4", "3.9.0"))
    assert(!Pipelining.isCompatible("2.13.18", "3.9.0"))
    assert(!Pipelining.isCompatible("2.12.21", "2.13.18"))
  }
}
