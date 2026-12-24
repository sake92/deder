package ba.sake.deder

class DocSiteIntegrationSuite extends BaseIntegrationSuite {

  test("docSite documents a module and its dependencies in one site") {
    withTestProject("sample-projects/doc-site") { projectPath =>
      val greeter = projectPath / "core/src/core/Greeter.scala"
      os.write.over(greeter, os.read(greeter).replace("__CORE_DOC__", "Greets someone politely."))
      val site = projectPath / ".deder/out/app/docSite/site"

      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "docSite", "-m", "app")
        assert(res.exitCode == 0, res.out.text() + res.err.text())
        assert(os.exists(site / "index.html"))
        // the dependency's docs are in the app's site
        assert(os.read(site / "core/Greeter$.html").contains("Greets someone politely."))
        assert(os.exists(site / "app.html"))
      }

      // editing only a doc comment in the dependency regenerates the site
      os.write.over(greeter, os.read(greeter).replace("Greets someone politely.", "Greets someone loudly."))
      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "docSite", "-m", "app")
        assert(res.exitCode == 0, res.out.text() + res.err.text())
        assert(os.read(site / "core/Greeter$.html").contains("Greets someone loudly."))
      }

      // Scaladoc 2 gets lib213's compile-only JARs, compiler plugins and scalacOptions
      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "docSite", "-m", "app213")
        assert(res.exitCode == 0, res.out.text() + res.err.text())
        assert(os.exists(projectPath / ".deder/out/app213/docSite/site/lib213/Lib213$.html"))
      }

      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "docSite", "-m", "mixed")
        val allOut = res.out.text() + res.err.text()
        assert(res.exitCode != 0, allOut)
        assert(allOut.contains("docSite needs one Scala version line"), allOut)
        assert(allOut.contains("Scala 2.13 (old)"), allOut)
      }
    }
  }
}
