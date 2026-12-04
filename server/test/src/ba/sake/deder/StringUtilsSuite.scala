package ba.sake.deder

class StringUtilsSuite extends munit.FunSuite {

  private val modules = Seq("common", "frontend", "backend", "backend-test", "uber", "uber-test")
  private val tasks = Seq("compile", "compileClasspath", "deps", "repl", "run", "test", "assembly")

  test("suggests entries starting with the attempt") {
    assertEquals(StringUtils.recommend("compil", tasks), Seq("compile", "compileClasspath"))
  }

  test("suggests entries containing the attempt") {
    assertEquals(StringUtils.recommend("test", modules), Seq("uber-test", "backend-test"))
  }

  test("suggests close typos") {
    assertEquals(StringUtils.recommend("bakend", modules), Seq("backend"))
    assertEquals(StringUtils.recommend("tset", tasks), Seq("test"))
    assertEquals(StringUtils.recommend("asembly", tasks), Seq("assembly"))
  }

  test("suggests nothing when no entry is close") {
    assertEquals(StringUtils.recommend("nope", modules), Seq.empty)
    assertEquals(StringUtils.recommend("nope", tasks), Seq.empty)
  }
}
