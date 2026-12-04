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
}
