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

  // it used to hang when at least as many tasks were watched as there are carrier threads (CPU cores)
  test("a config edit while many tasks are watched doesn't hang the server") {
    withTestProject("sample-projects/multi") { projectPath =>
      val pkl = projectPath / "deder.pkl"
      val props = projectPath / ".deder/server.properties"
      val oneCpu = "-XX:ActiveProcessorCount=1"
      os.write.append(props, s"\nJAVA_OPTS=$oneCpu\n")
      val watchOut = projectPath / "watch.log"
      val watch = os
        .proc("java", "-jar", dederClientPath, "exec", "-t", "compile", "--watch")
        .spawn(cwd = projectPath, stdout = watchOut, mergeErrIntoOut = true)
      try {
        val deadline = System.currentTimeMillis() + 120_000
        while !(os.exists(watchOut) && os.read(watchOut).contains("in watch mode")) do {
          assert(watch.isAlive() && System.currentTimeMillis() < deadline, os.read(watchOut))
          Thread.sleep(200)
        }
        for i <- 1 to 3 do {
          os.write.append(pkl, s"\n// edit $i\n")
          val res = os
            .proc("java", "-jar", dederClientPath, "modules")
            .call(cwd = projectPath, check = false, stderr = os.Pipe, timeout = 30_000)
          assertEquals(res.exitCode, 0, s"round $i: ${res.err.text()}")
        }
      } finally {
        watch.destroy()
        // a hung server can't be shut down normally
        if !isResponsive(projectPath) then
          ProcessHandle.of(os.read(projectPath / ".deder/server.lock").trim.toLong).ifPresent(p => { p.destroyForcibly(); () })
      }
    }
  }

  private def isResponsive(projectPath: os.Path): Boolean =
    os.proc("java", "-jar", dederClientPath, "modules")
      .call(cwd = projectPath, check = false, stderr = os.Pipe, timeout = 10_000)
      .exitCode == 0
}
