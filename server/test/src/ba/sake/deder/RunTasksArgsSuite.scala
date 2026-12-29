package ba.sake.deder

class RunTasksArgsSuite extends munit.FunSuite {
  import ba.sake.deder.coretasks.RunTasks.appArgs

  test("the first -- separates and is dropped, like for test tasks") {
    assertEquals(appArgs(Seq("--", "--port", "8080")), Seq("--port", "8080"))
    assertEquals(appArgs(Seq("x", "--", "-m", "y")), Seq("x", "-m", "y"))
  }

  test("args without -- are unchanged, a second -- reaches the app") {
    assertEquals(appArgs(Seq("--port", "8080")), Seq("--port", "8080"))
    assertEquals(appArgs(Seq("--", "a", "--", "b")), Seq("a", "--", "b"))
    assertEquals(appArgs(Seq.empty), Seq.empty)
  }
}
