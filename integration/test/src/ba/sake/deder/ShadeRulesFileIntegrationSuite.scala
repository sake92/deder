package ba.sake.deder

class ShadeRulesFileIntegrationSuite extends BaseIntegrationSuite {

  test("a shade rules file outside the project is used and tracked, a missing one fails assembly") {
    withTestProject("sample-projects/multi") { project =>
      val rules = os.temp("rule app.** first.app.@1\n", suffix = ".rules")
      writeConfig(project, rules.toString.replace("\\", "/"))
      os.write(
        project / "app/src/Main.java",
        """package app;
          |public class Main {
          |  public static void main(String[] args) { System.out.println(Main.class.getName()); }
          |}
          |""".stripMargin,
        createFolders = true
      )
      assertAssemblyMain(project, "first.app.Main")

      os.write.over(rules, "rule app.** second.app.@1\n")
      assertAssemblyMain(project, "second.app.Main")

      writeConfig(project, "typo.rules")
      val res = assembly(project)
      val out = res.out.text() + res.err.text()
      assertNotEquals(res.exitCode, 0, out)
      assert(out.contains("`shadeRulesFile` of module `app` not found"), out)
    }
  }

  private def writeConfig(project: os.Path, shadeRulesFile: String): Unit =
    os.write.over(project / "deder.pkl", s"""amends "../../config/resources/ba/sake/deder/config/DederProject.pkl"
      |modules {
      |  new JavaModule {
      |    id = "app"
      |    publish = false
      |    shadeRulesFile = "$shadeRulesFile"
      |  }
      |}
      |""".stripMargin)

  private def assembly(project: os.Path) =
    executeDederCommand(project, "exec", "--no-color", "-t", "assembly", "-m", "app")

  private def assertAssemblyMain(project: os.Path, mainClass: String): Unit = {
    val res = assembly(project)
    assertEquals(res.exitCode, 0, res.out.text() + res.err.text())
    val jar = project / ".deder/out/app/assembly/out.jar"
    val out = os.proc("java", "-cp", jar, mainClass).call(cwd = project, stderr = os.Pipe).out.text().trim
    assertEquals(out, mainClass)
  }
}
