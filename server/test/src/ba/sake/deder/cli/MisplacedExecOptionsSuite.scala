package ba.sake.deder.cli

class MisplacedExecOptionsSuite extends munit.FunSuite {
  import CliClientMessageHandler.misplacedExecOptions

  test("finds deder exec options among task args") {
    assertEquals(misplacedExecOptions(Seq("nope.Suite", "--format", "json")), Seq("--format"))
    assertEquals(misplacedExecOptions(Seq("Main", "-w", "--watch")), Seq("-w", "--watch"))
    assertEquals(misplacedExecOptions(Seq("Main", "--log-level=debug")), Seq("--log-level=debug"))
  }

  test("ignores app/framework flags and anything after --") {
    assertEquals(misplacedExecOptions(Seq("--port", "8080", "-Dx=y")), Seq.empty)
    assertEquals(misplacedExecOptions(Seq("MySuite", "--", "-m", "--format")), Seq.empty)
    assertEquals(misplacedExecOptions(Seq.empty), Seq.empty)
  }
}
