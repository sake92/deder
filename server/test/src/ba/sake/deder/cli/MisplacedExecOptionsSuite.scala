package ba.sake.deder.cli

class MisplacedExecOptionsSuite extends munit.FunSuite {
  import CliClientMessageHandler.{misplacedExecOptions, parseExecOptions}

  test("rejects unknown options before task args") {
    val typo = parseExecOptions(Seq("-t", "compile", "--wacth"))
    assert(typo.left.exists(_.contains("Unknown option '--wacth'. Did you mean '--watch'?")), typo)
    // everything after the typo would be ignored too
    assert(parseExecOptions(Seq("--wacth", "-t", "compile")).isLeft)
    val appOption = parseExecOptions(Seq("-t", "run", "--port", "8080"))
    assert(appOption.left.exists(_.contains("deder exec -t run -- --port")), appOption)
  }

  test("accepts task args") {
    def taskArgs(args: String*) = parseExecOptions(args).map(_.args.value)
    assertEquals(taskArgs("-t", "compile", "--watch"), Right(Seq.empty))
    assertEquals(taskArgs("-t", "run", "--", "--port", "8080"), Right(Seq("--", "--port", "8080")))
    assertEquals(taskArgs("-t", "runMain", "app.Main", "--port"), Right(Seq("app.Main", "--port")))
    assertEquals(taskArgs("-t", "test", "~my.Suite"), Right(Seq("~my.Suite")))
  }

  test("accepts --failed only for test tasks") {
    assertEquals(parseExecOptions(Seq("-t", "test", "--failed", "my.Suite")).map(_.failed.value), Right(true))
    val compile = parseExecOptions(Seq("--failed"))
    assert(compile.left.exists(_.contains("works only with tasks test and testInMemory, not with 'compile'")), compile)
  }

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
