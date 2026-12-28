package ba.sake.deder

class NestedModuleAssemblyIntegrationSuite extends BaseIntegrationSuite {

  test("assembly works for modules in nested folders, with and without shading") {
    withTestProject("sample-projects/multi") { project =>
      os.write.over(project / "deder.pkl", """amends "../../config/resources/ba/sake/deder/config/DederProject.pkl"
        |modules {
        |  new JavaModule {
        |    id = "plain"
        |    root = "modules/plain"
        |    publish = false
        |    mainClass = "app.Main"
        |  }
        |  new JavaModule {
        |    id = "shaded"
        |    root = "modules/shaded"
        |    publish = false
        |    mainClass = "app.Main"
        |    shadeRulesFile = "shade.rules"
        |  }
        |}
        |""".stripMargin)
      for module <- Seq("plain", "shaded") do
        os.write(project / "modules" / module / "src/Main.java",
          """package app;
            |public class Main {
            |  public static void main(String[] args) { System.out.println(Main.class.getName()); }
            |}
            |""".stripMargin, createFolders = true)
      // relative to the module root
      os.write(project / "modules/shaded/shade.rules", "rule app.** shaded.app.@1\n")

      val res = executeDederCommand(project, "exec", "--no-color", "-t", "assembly", "-m", "plain", "-m", "shaded")
      assertEquals(res.exitCode, 0, res.out.text() + res.err.text())
      assertEquals(runMain(project, "plain", "app.Main"), "app.Main")
      assertEquals(runMain(project, "shaded", "shaded.app.Main"), "shaded.app.Main")
    }
  }

  private def runMain(project: os.Path, module: String, mainClass: String): String = {
    val jar = project / ".deder/out" / module / "assembly/out.jar"
    os.proc("java", "-cp", jar, mainClass).call(cwd = project, stderr = os.Pipe).out.text().trim
  }
}
