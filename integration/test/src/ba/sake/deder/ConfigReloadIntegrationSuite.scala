package ba.sake.deder

class ConfigReloadIntegrationSuite extends BaseIntegrationSuite {

  test("a command right after a config edit uses the new config") {
    withTestProject("sample-projects/multi") { projectPath =>
      val pkl = projectPath / "deder.pkl"
      val original = os.read(pkl)
      executeDederCommand(projectPath, "modules")
      // the file watcher needs a while to notice an edit, so one round could pass by luck
      for i <- 1 to 15 do {
        os.write.over(pkl, original.replace("id = \"common\"", s"id = \"common$i\""))
        val res = executeDederCommand(projectPath, "modules")
        assert(res.out.text().contains(s"common$i"), s"round $i: ${res.out.text()} ${res.err.text()}")
      }
    }
  }

  test("a config that is still being written is not reported as an error") {
    withTestProject("sample-projects/multi") { projectPath =>
      val pkl = projectPath / "deder.pkl"
      val original = os.read(pkl)
      executeDederCommand(projectPath, "modules")
      for i <- 1 to 5 do {
        os.write.over(pkl, "")
        val writer = Thread.ofVirtual().start { () =>
          Thread.sleep(60)
          os.write.over(pkl, original)
        }
        val res = executeDederCommand(projectPath, "modules")
        writer.join()
        assertEquals(res.exitCode, 0, s"round $i: ${res.err.text()}")
      }
    }
  }
}
