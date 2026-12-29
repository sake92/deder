package ba.sake.deder

class ShutdownAllSuite extends BaseIntegrationSuite {

  // Every `--all` here must go through this: without the limit it would stop the developer's own servers.
  private def shutdownAll(under: os.Path, args: String*): os.CommandResult =
    os.proc("java", s"-Ddeder.internal.shutdownAllUnder=$under", "-jar", dederClientPath, "shutdown", "--all", args)
      .call(cwd = under, stderr = os.Pipe, check = false)

  private def serverProcess(project: os.Path): ProcessHandle =
    ProcessHandle.of(os.read(project / ".deder/server.lock").trim.toLong).orElseThrow()

  test("shutdown --all stops the servers of all projects, from a directory without a project") {
    assume(!scala.util.Properties.isWin, "not supported on Windows")
    val base = RepoRoot.path / "tmp" / s"shutdown-all-${System.nanoTime()}"
    val projects = Seq(base / "one", base / "two")
    projects.foreach { project =>
      stageTestProject(os.rel / "sample-projects/multi", project)
      // one level deeper than usual
      val config = os.read(project / "deder.pkl").replace("\"../../config/", "\"../../../config/")
      os.write.over(project / "deder.pkl", config)
      os.write(
        project / ".deder/server.properties",
        s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
        createFolders = true
      )
    }
    try {
      projects.foreach(p => assertEquals(executeDederCommand(p, "version").exitCode, 0))
      val servers = projects.map(serverProcess)

      val dryRun = shutdownAll(base, "--dry-run")
      assertEquals(dryRun.exitCode, 0)
      projects.zip(servers).foreach { (project, server) =>
        assert(dryRun.out.text().contains(s"Would stop PID ${server.pid}  $project"), dryRun.out.text())
        assert(server.isAlive, "--dry-run must not stop servers")
      }

      val stopped = shutdownAll(base)
      assertEquals(stopped.exitCode, 0, stopped.out.text())
      projects.zip(servers).foreach { (project, server) =>
        assert(stopped.out.text().contains(s"Stopped PID ${server.pid}  $project"), stopped.out.text())
        assert(!server.isAlive)
      }
      assert(!os.exists(base / ".deder"), "must not create .deder outside a project")

      val again = shutdownAll(base)
      assertEquals(again.exitCode, 0)
      assertEquals(again.out.text().trim, "No running Deder servers found.")
    } finally projects.foreach(executeDederCommand(_, "shutdown"))
  }

  test("shutdown --all stops every server running in the same project, also a frozen one") {
    assume(!scala.util.Properties.isWin, "not supported on Windows")
    withTestProject(os.rel / "sample-projects/multi") { project =>
      assertEquals(executeDederCommand(project, "version").exitCode, 0)
      val first = serverProcess(project)
      // without the lock file a second server can start
      os.remove(project / ".deder/server.lock")
      os.proc("kill", "-STOP", first.pid).call()
      val second = os
        .proc("java", "-cp", dederServerPath, "ba.sake.deder.ServerMain", "--root-dir", project)
        .spawn(cwd = project, stdout = project / "second.log", mergeErrIntoOut = true)
      try {
        val lock = project / ".deder/server.lock"
        val deadline = System.currentTimeMillis() + 60_000
        while !(os.exists(lock) && os.read(lock).trim == second.wrapped.pid.toString) do {
          assert(second.isAlive() && System.currentTimeMillis() < deadline, "second server did not start")
          Thread.sleep(100)
        }
        val stopped = shutdownAll(project)
        assertEquals(stopped.exitCode, 0, stopped.out.text())
        assert(stopped.out.text().contains(s"Stopped PID ${first.pid} "), stopped.out.text())
        assert(stopped.out.text().contains(s"Stopped PID ${second.wrapped.pid} "), stopped.out.text())
        assert(!first.isAlive && !second.isAlive())
      } finally {
        first.destroyForcibly()
        second.destroy(shutdownGracePeriod = 0)
      }
    }
  }

  test("invalid shutdown options and --help don't stop the project's server") {
    withTestProject(os.rel / "sample-projects/multi") { project =>
      assertEquals(executeDederCommand(project, "version").exitCode, 0)
      val server = serverProcess(project)
      assertEquals(executeDederCommand(project, "shutdown", "--dry-run").exitCode, 1)
      assertEquals(executeDederCommand(project, "shutdown", "--al").exitCode, 1)
      assertEquals(executeDederCommand(project, "shutdown", "--help").exitCode, 0)
      assert(server.isAlive)
    }
  }
}
