package ba.sake.deder

trait NewProjectSupport extends BaseIntegrationSuite {

  /** Creates a project from a template in tmp/, pointed at this repo's schema and server. */
  protected def withNewProject(template: String, extraArgs: String*)(testCode: os.Path => Unit): Unit = {
    val parent = os.pwd / "tmp" / s"new-$template-${System.nanoTime()}"
    os.makeDir.all(parent)
    val name = if template == "plugin" then "my-plugin" else s"my-$template"
    val res = executeDederCommand(parent, Seq("new", name, "-t", template) ++ extraArgs*)
    assert(res.exitCode == 0, res.out.text() + res.err.text())
    assert(res.out.text().contains(s"Created $name from the $template template"), res.out.text())
    val projectPath = parent / name

    // the template amends the published schema: use this repo's, like the staged sample projects
    val schema = (os.pwd / "config/resources/ba/sake/deder/config/DederProject.pkl").relativeTo(projectPath)
    val lines = os.read.lines(projectPath / "deder.pkl")
    assert(lines.head.startsWith("amends \"https://sake92.github.io/deder/config/"), lines.head)
    os.write.over(projectPath / "deder.pkl", (Seq(s"""amends "$schema"""") ++ lines.tail).mkString("\n"))
    os.write.over(
      projectPath / ".deder/server.properties",
      s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
      createFolders = true
    )
    try testCode(projectPath)
    finally executeDederCommand(projectPath, "shutdown")
  }
}
