package ba.sake.deder

import java.security.MessageDigest

/** The versions are fake: the same server JAR, put in a separate global cache under different versions. */
class ServerVersionChangeSuite extends BaseIntegrationSuite {

  private val cacheDir = RepoRoot.path / "tmp" / s"version-change-cache-${System.nanoTime()}"
  private val env = Map("DEDER_CACHE" -> cacheDir.toString)

  override def beforeAll(): Unit =
    for
      version <- Seq("v0.0.1", "v0.0.2")
      (name, jar) <- Seq("deder-server.jar" -> dederServerPath, "deder-test-runner.jar" -> dederTestRunnerPath)
    do {
      val target = cacheDir / "artifacts" / version / name
      os.copy(os.Path(jar), target, createFolders = true)
      val hash = MessageDigest.getInstance("SHA-256").digest(os.read.bytes(target))
      os.write(target / os.up / s"$name.sha256", hash.map(b => f"$b%02x").mkString)
    }

  private def setVersion(project: os.Path, version: String): Unit =
    os.write.over(project / ".deder/server.properties", s"version=$version\nmaxConnectSeconds=300\n")

  private def deder(project: os.Path, args: String*): os.CommandResult =
    executeDederCommandWithEnv(project, env, args*)

  private def serverPid(project: os.Path): Long = os.read(project / ".deder/server.lock").trim.toLong

  private def withRunningServer(test: os.Path => Unit): Unit =
    withTestProject(os.rel / "sample-projects/multi") { project =>
      setVersion(project, "v0.0.1")
      assertEquals(deder(project, "version").exitCode, 0)
      test(project)
    }

  private def assertRestarted(project: os.Path, res: os.CommandResult, oldPid: Long): Unit = {
    assertEquals(res.exitCode, 0, res.err.text())
    assert(res.err.text().contains("Server version changed (v0.0.1 -> v0.0.2), restarting"), res.err.text())
    assertNotEquals(serverPid(project), oldPid)
    assert(!ProcessHandle.of(oldPid).filter(_.isAlive).isPresent, "old server is still running")
  }

  test("an idle server is restarted when the configured version changes") {
    withRunningServer { project =>
      val oldPid = serverPid(project)
      assertEquals(deder(project, "version").exitCode, 0)
      assertEquals(serverPid(project), oldPid, "same version must not restart the server")

      setVersion(project, "v0.0.2")
      val doctor = deder(project, "doctor")
      assert(doctor.out.text().contains("running version v0.0.1, but v0.0.2 is configured"), doctor.out.text())
      assertEquals(serverPid(project), oldPid, "doctor must not restart the server")

      assertRestarted(project, deder(project, "version"), oldPid)

      val newPid = serverPid(project)
      val again = deder(project, "version")
      assert(!again.err.text().contains("Server version changed"), again.err.text())
      assertEquals(serverPid(project), newPid)
    }
  }

  test("a server used by a watching client is kept until that client is gone") {
    withRunningServer { project =>
      val oldPid = serverPid(project)
      val watchOut = project / "watch.log"
      val watch = os
        .proc("java", "-jar", dederClientPath, "exec", "-t", "compile", "-m", "common", "--watch")
        .spawn(cwd = project, env = env, stdout = watchOut, mergeErrIntoOut = true)
      try {
        val deadline = System.currentTimeMillis() + 120_000
        while !(os.exists(watchOut) && os.read(watchOut).contains("COMPILED")) do {
          assert(watch.isAlive() && System.currentTimeMillis() < deadline, os.read(watchOut))
          Thread.sleep(200)
        }
        setVersion(project, "v0.0.2")
        val res = deder(project, "version")
        assertEquals(res.exitCode, 0)
        assert(res.err.text().contains(s"another deder command is using the server (PID ${watch.wrapped.pid})"), res.err.text())
        assertEquals(serverPid(project), oldPid)
        assert(watch.isAlive())
      } finally watch.destroy()
      watch.waitFor()
      assertRestarted(project, deder(project, "version"), oldPid)
    }
  }

  test("concurrent commands restart the server once") {
    withRunningServer { project =>
      val oldPid = serverPid(project)
      setVersion(project, "v0.0.2")
      val clients = (1 to 3).map { i =>
        os.proc("java", "-jar", dederClientPath, "version")
          .spawn(cwd = project, env = env, stdout = project / s"client-$i.log", mergeErrIntoOut = true)
      }
      clients.foreach(_.waitFor())
      val outputs = (1 to 3).map(i => os.read(project / s"client-$i.log"))
      assertEquals(clients.map(_.exitCode()), Seq(0, 0, 0), outputs.mkString("\n---\n"))
      // a client that has just started can look like it uses the server, then the next command restarts it
      assert(outputs.count(_.contains("restarting the server")) <= 1, outputs.mkString("\n---\n"))
      assertEquals(deder(project, "version").exitCode, 0)
      assertNotEquals(serverPid(project), oldPid)
    }
  }

  test("the running server is kept when the new version can't be downloaded") {
    withRunningServer { project =>
      val oldPid = serverPid(project)
      setVersion(project, "v0.0.0-missing")
      val res = deder(project, "version")
      assertEquals(res.exitCode, 0)
      assert(res.err.text().contains("v0.0.0-missing could not be downloaded"), res.err.text())
      assertEquals(serverPid(project), oldPid)
    }
  }

  test("a version that doesn't exist gives a clear error, and going back to the previous one works") {
    withRunningServer { project =>
      assertEquals(deder(project, "shutdown").exitCode, 0)
      setVersion(project, "v0.0.0-missing")
      val missing = deder(project, "version")
      assertEquals(missing.exitCode, 1)
      assert(missing.err.text().contains("Deder v0.0.0-missing not found"), missing.err.text())
      assert(!missing.err.text().contains("\tat "), missing.err.text())

      setVersion(project, "v0.0.1")
      val back = deder(project, "version")
      assertEquals(back.exitCode, 0, back.err.text())
    }
  }
}
