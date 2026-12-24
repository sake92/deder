package ba.sake.deder.publish

class GitSemVerSuite extends munit.FunSuite {

  test("parseDescribeOutput returns version when exactly on tag") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3"), "1.2.3")
  }

  test("parseDescribeOutput returns version without v prefix") {
    assertEquals(GitSemVer.parseDescribeOutput("v0.0.1"), "0.0.1")
  }

  test("parseDescribeOutput returns bumped SNAPSHOT when commits ahead") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3-5-gabcdef"), "1.2.4-SNAPSHOT")
  }

  test("parseDescribeOutput returns bumped SNAPSHOT for larger commit counts") {
    assertEquals(GitSemVer.parseDescribeOutput("v0.5.0-123-g1234567"), "0.5.1-SNAPSHOT")
  }

  test("parseDescribeOutput returns bumped SNAPSHOT when commits ahead and dirty") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3-5-gabcdef-dirty"), "1.2.4-SNAPSHOT")
  }

  test("parseDescribeOutput returns bumped SNAPSHOT when exactly on tag but dirty") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3-dirty"), "1.2.4-SNAPSHOT")
  }

  test("parseDescribeOutput returns bumped SNAPSHOT for dirty without v prefix") {
    assertEquals(GitSemVer.parseDescribeOutput("1.0.0-dirty"), "1.0.1-SNAPSHOT")
  }

  test("parseDescribeOutput preserves pre-release suffix on exact tag") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-RC1"), "1.0.0-RC1")
  }

  test("parseDescribeOutput preserves pre-release suffix with alpha") {
    assertEquals(GitSemVer.parseDescribeOutput("v2.0.0-alpha.1"), "2.0.0-alpha.1")
  }

  test("parseDescribeOutput returns a SNAPSHOT of the version for commits after a pre-release tag") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-rc.1-3-gabcdef"), "1.0.0-SNAPSHOT")
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-RC1-3-gabcdef-dirty"), "1.0.0-SNAPSHOT")
    assertEquals(GitSemVer.parseDescribeOutput("v2.0.0-alpha-2-12-g1234567"), "2.0.0-SNAPSHOT")
  }

  test("parseDescribeOutput returns a SNAPSHOT of the version when dirty on a pre-release tag") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-rc.1-dirty"), "1.0.0-SNAPSHOT")
  }

  test("parseDescribeOutput returns default for non-semver tag") {
    assertEquals(GitSemVer.parseDescribeOutput("some-random-tag"), GitSemVer.DefaultVersion)
  }

  test("parseDescribeOutput returns default for empty string") {
    assertEquals(GitSemVer.parseDescribeOutput(""), GitSemVer.DefaultVersion)
  }

  test("parseDescribeOutput handles zero patch version ahead") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-1-g1234567"), "1.0.1-SNAPSHOT")
  }

  test("parseDescribeOutput handles major-only bumps") {
    assertEquals(GitSemVer.parseDescribeOutput("v2.0.0"), "2.0.0")
  }

  test("detectVersion returns version from git in a real git repo") {
    // This test will work in the deder project itself which is a git repo
    val version = GitSemVer.detectVersion(os.pwd)
    assert(version.nonEmpty, "Version should not be empty")
    assert(
      version.matches("""\d+\.\d+\.\d+.*"""),
      s"Version '$version' should match semver pattern"
    )
  }

  test("detectVersion returns default for non-git directory") {
    val tmpDir = os.temp.dir()
    try {
      val version = GitSemVer.detectVersion(tmpDir)
      assertEquals(version, GitSemVer.DefaultVersion)
    } finally {
      os.remove.all(tmpDir)
    }
  }

  // --- snapshot mode (DEDER_VERSION_SNAPSHOT=true) ---

  test("snapshot mode bumps patch when exactly on a clean tag") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3", snapshot = true), "1.2.4-SNAPSHOT")
  }

  test("snapshot mode keeps bumped SNAPSHOT when commits ahead") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3-5-gabcdef", snapshot = true), "1.2.4-SNAPSHOT")
  }

  test("snapshot mode keeps bumped SNAPSHOT when dirty") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.2.3-dirty", snapshot = true), "1.2.4-SNAPSHOT")
  }

  test("snapshot mode turns an exact pre-release tag into a SNAPSHOT of its version") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-RC1", snapshot = true), "1.0.0-SNAPSHOT")
  }

  test("snapshot mode turns commits after a pre-release tag into a SNAPSHOT of its version") {
    assertEquals(GitSemVer.parseDescribeOutput("v1.0.0-RC1-3-gabcdef", snapshot = true), "1.0.0-SNAPSHOT")
  }

  test("snapshot mode returns default for non-semver tag") {
    assertEquals(GitSemVer.parseDescribeOutput("some-random-tag", snapshot = true), GitSemVer.DefaultVersion)
  }

  test("snapshotRequested reads the client env when present") {
    assert(GitSemVer.snapshotRequested(Map("DEDER_VERSION_SNAPSHOT" -> "true"), Map.empty))
    assert(GitSemVer.snapshotRequested(Map("DEDER_VERSION_SNAPSHOT" -> " TRUE "), Map.empty))
    assert(!GitSemVer.snapshotRequested(Map("DEDER_VERSION_SNAPSHOT" -> "false"), Map.empty))
    assert(!GitSemVer.snapshotRequested(Map("DEDER_VERSION_SNAPSHOT" -> "1"), Map.empty))
  }

  test("snapshotRequested ignores the server env when the client env is present") {
    // the server env is fixed at server start; a CLI request without the var must not inherit a stale value
    assert(!GitSemVer.snapshotRequested(Map("PATH" -> "/bin"), Map("DEDER_VERSION_SNAPSHOT" -> "true")))
  }

  test("snapshotRequested falls back to the server env without a client env (BSP)") {
    assert(GitSemVer.snapshotRequested(Map.empty, Map("DEDER_VERSION_SNAPSHOT" -> "true")))
    assert(!GitSemVer.snapshotRequested(Map.empty, Map.empty))
  }

  test("detectVersion in a git repo tagged on HEAD: release by default, SNAPSHOT in snapshot mode") {
    val repo = os.temp.dir()
    try {
      def git(args: String*): Unit =
        os.proc("git" +: args).call(cwd = repo, stdout = os.Pipe, stderr = os.Pipe)
      git("init", "-q")
      git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "--allow-empty", "-m", "init")
      git("tag", "v0.7.1")
      assertEquals(GitSemVer.detectVersion(repo), "0.7.1")
      assertEquals(GitSemVer.detectVersion(repo, snapshot = true), "0.7.2-SNAPSHOT")
      git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "--allow-empty", "-m", "next")
      assertEquals(GitSemVer.detectVersion(repo), "0.7.2-SNAPSHOT")
      assertEquals(GitSemVer.detectVersion(repo, snapshot = true), "0.7.2-SNAPSHOT")
    } finally {
      // git makes its object files read-only, and Windows doesn't delete those
      os.walk(repo).foreach(_.toIO.setWritable(true))
      os.remove.all(repo)
    }
  }
}

