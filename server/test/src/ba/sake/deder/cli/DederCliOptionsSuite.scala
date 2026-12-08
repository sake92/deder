package ba.sake.deder.cli

class DederCliOptionsSuite extends munit.FunSuite {

  test("every server command accepts --no-color") {
    val parsed: Seq[(String, Either[String, Boolean])] = Seq(
      "modules" -> mainargs.Parser[DederCliModulesOptions].constructEither(Seq("--no-color")).map(_.noColor.value),
      "tasks" -> mainargs.Parser[DederCliTasksOptions].constructEither(Seq("--no-color")).map(_.noColor.value),
      "plugins" -> mainargs.Parser[DederCliPluginsOptions].constructEither(Seq("--no-color")).map(_.noColor.value),
      "plan" -> mainargs.Parser[DederCliPlanOptions]
        .constructEither(Seq("-m", "app", "-t", "compile", "--no-color"))
        .map(_.noColor.value),
      "clean" -> mainargs.Parser[DederCliCleanOptions].constructEither(Seq("--no-color")).map(_.noColor.value),
      "import" -> mainargs.Parser[DederCliImportOptions].constructEither(Seq("--no-color")).map(_.noColor.value),
      "exec" -> mainargs.Parser[DederCliExecOptions].constructEither(Seq("--no-color")).map(_.noColor.value)
    )
    parsed.foreach { case (command, result) =>
      assertEquals(result, Right(true), s"$command should accept --no-color")
    }
  }

  private def parseModules(args: String*): DederCliModulesOptions =
    mainargs.Parser[DederCliModulesOptions].constructEither(args).fold(e => fail(e), identity)

  test("modules without -m shows the whole graph") {
    val opts = parseModules()
    assertEquals(opts.effectiveDepthDown, Int.MaxValue)
    assertEquals(opts.effectiveDepthUp, Int.MaxValue)
  }

  test("modules -m only filters, it does not pull in neighbours") {
    val opts = parseModules("-m", "~example%")
    assertEquals(opts.effectiveDepthDown, 0)
    assertEquals(opts.effectiveDepthUp, 0)
  }

  test("modules -m with explicit depths uses them") {
    val opts = parseModules("-m", "app", "--depth-down", "2", "--depth-up", "1")
    assertEquals(opts.effectiveDepthDown, 2)
    assertEquals(opts.effectiveDepthUp, 1)
    assertEquals(parseModules("-m", "app", "--depth-up", "1").effectiveDepthDown, 0)
  }
}
