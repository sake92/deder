package ba.sake.deder

trait NewProjectSupport extends BaseIntegrationSuite {

  /** Creates a project from a template in tmp/, pointed at this repo's schema and server. */
  protected def withNewProject(template: String, extraArgs: String*)(testCode: os.Path => Unit): Unit = {
    val parent = RepoRoot.path / "tmp" / s"new-$template-${System.nanoTime()}"
    os.makeDir.all(parent)
    val name = if template == "plugin" then "my-plugin" else s"my-$template"
    val res = executeDederCommand(parent, Seq("new", name, "-t", template) ++ extraArgs*)
    assert(res.exitCode == 0, res.out.text() + res.err.text())
    assert(res.out.text().contains(s"Created $name from the $template template"), res.out.text())
    val projectPath = parent / name

    // the template depends on the published Deder config package: use this repo's, as a local dependency
    assert(os.read(projectPath / "deder.pkl").startsWith("amends \"@deder/DederProject.pkl\""))
    useLocalConfigPackage(projectPath / "PklProject")
    if os.exists(projectPath / "pkl/PklProject") then useLocalConfigPackage(projectPath / "pkl/PklProject")
    os.write.over(
      projectPath / ".deder/server.properties",
      s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
      createFolders = true
    )
    try testCode(projectPath)
    finally executeDederCommand(projectPath, "shutdown")
  }

}
