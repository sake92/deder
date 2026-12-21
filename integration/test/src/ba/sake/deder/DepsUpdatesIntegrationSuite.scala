package ba.sake.deder

import ba.sake.tupson.*

class DepsUpdatesIntegrationSuite extends BaseIntegrationSuite {

  private case class Updates(patch: Option[String], minor: Option[String], major: Option[String]) derives JsonRW
  private case class Update(name: String, artifact: String, current: String, updates: Updates) derives JsonRW
  private case class ModuleUpdates(updates: Seq[Update]) derives JsonRW
  private case class Output(results: Map[String, ModuleUpdates]) derives JsonRW

  test("depsUpdates reports newer versions grouped into patch, minor and major") {
    withTestProject("sample-projects/deps-updates") { projectPath =>
      val localRepoUrl = (projectPath / "local-repo").toNIO.toUri.toString
      os.write.over(
        projectPath / "deder.pkl",
        os.read(projectPath / "deder.pkl").replace("__LOCAL_REPO_URL__", localRepoUrl)
      )

      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "depsUpdates", "-m", "app")
        val allOut = res.out.text() + res.err.text()
        assert(res.exitCode == 0, allOut)
        // 2.1.0-RC1 is a pre-release, so it's hidden
        assert(allOut.contains("com.example:greeter  1.0.0  →  patch 1.0.1, minor 1.1.0, major 2.0.0"), allOut)
        assert(allOut.contains("Could not list versions of `com.example:missing`"), allOut)
      }

      locally {
        val res = executeDederCommand(
          projectPath, "exec", "--no-color", "--log-level", "warning", "-t", "depsUpdates", "-m", "app", "--format", "json"
        )
        val out = res.out.text()
        assert(res.exitCode == 0, s"$out\n${res.err.text()}")
        val updates = out.parseJson[Output].results("app").updates
        assertEquals(
          updates,
          Seq(Update("com.example:greeter", "com.example:greeter", "1.0.0", Updates(Some("1.0.1"), Some("1.1.0"), Some("2.0.0"))))
        )
      }
    }
  }
}
