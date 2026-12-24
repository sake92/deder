package ba.sake.deder

import java.util.jar.JarFile
import scala.compiletime.uninitialized
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import org.apache.maven.model.io.xpp3.MavenXpp3Reader

class PublishIntegrationSuite extends BaseIntegrationSuite {

  private var projectPath: os.Path = uninitialized

  override def beforeAll(): Unit = {
    projectPath = stagedServerProject(os.RelPath("sample-projects/publish"))
    // Server auto-starts on the first executeDederCommand call.
  }

  override def afterAll(): Unit = {
    executeDederCommand(projectPath, "shutdown")
  }

  // --- shared-server tests (8 tests, no mutations to the fixture) ---

  test("deder should make publishArtifacts") {
    executeDederCommand(projectPath, "exec", "-m", "lib1", "-t", "publishArtifacts").out.text()
    locally {
      val publishArtifactsPath = projectPath / ".deder/out/lib1/publishArtifacts/artifacts"
      val pomContent = os.read(publishArtifactsPath / "lib1_3-0.0.1-SNAPSHOT.pom")
      val reader = new MavenXpp3Reader()
      val pom = reader.read(new java.io.StringReader(pomContent))
      assertEquals(pom.getGroupId, "com.example")
      assertEquals(pom.getArtifactId, "lib1_3")
      assertEquals(pom.getVersion, "0.0.1-SNAPSHOT")
      val deps = pom.getDependencies.asScala
      assertEquals(deps.length, 2)
      assert(deps.exists(_.getArtifactId == "scala3-library_3"))
      assert(deps.exists(_.getArtifactId == "os-lib_3"))
    }
  }

  test("publishArtifacts should contain exactly 4 files, no checksums") {
    executeDederCommand(projectPath, "exec", "-m", "lib1", "-t", "publishArtifacts").out.text()
    val artifactsDir = projectPath / ".deder/out/lib1/publishArtifacts/artifacts"
    val files = os.list(artifactsDir).map(_.last).sorted
    val expected = Seq(
      "lib1_3-0.0.1-SNAPSHOT.jar",
      "lib1_3-0.0.1-SNAPSHOT-javadoc.jar",
      "lib1_3-0.0.1-SNAPSHOT-sources.jar",
      "lib1_3-0.0.1-SNAPSHOT.pom"
    ).sorted
    assertEquals(files, expected, s"publishArtifacts must contain exactly 4 artifact files, no checksums, got: $files")
  }

  test("deder POM should only contain direct module deps, not transitive") {
    executeDederCommand(projectPath, "exec", "-m", "lib3", "-t", "publishArtifacts").out.text()
    val publishArtifactsPath = projectPath / ".deder/out/lib3/publishArtifacts/artifacts"
    val pomContent = os.read(publishArtifactsPath / "lib3_3-0.0.1-SNAPSHOT.pom")
    val reader = new MavenXpp3Reader()
    val pom = reader.read(new java.io.StringReader(pomContent))
    assertEquals(pom.getGroupId, "com.example")
    assertEquals(pom.getArtifactId, "lib3_3")
    val deps = pom.getDependencies.asScala.map(_.getArtifactId).sorted
    assertEquals(deps.length, 2) // only lib2_3 + scala3-library, not lib1_3 which is transitive
    assert(deps.contains("lib2_3"), s"Expected lib2_3 in deps, got: $deps")
    assert(!deps.contains("lib1_3"), s"Expected lib1_3 NOT in deps (transitive), got: $deps")
  }

  test("deder POM should contain all direct module deps when multiple exist") {
    executeDederCommand(projectPath, "exec", "-m", "lib4", "-t", "publishArtifacts").out.text()
    val publishArtifactsPath = projectPath / ".deder/out/lib4/publishArtifacts/artifacts"
    val pomContent = os.read(publishArtifactsPath / "lib4_3-0.0.1-SNAPSHOT.pom")
    val reader = new MavenXpp3Reader()
    val pom = reader.read(new java.io.StringReader(pomContent))
    val deps = pom.getDependencies.asScala.map(_.getArtifactId).sorted
    assertEquals(deps.length, 3) // 2 libs + scala3-library
    assert(deps.contains("lib1_3"), s"Expected lib1_3 in deps (direct dep), got: $deps")
    assert(deps.contains("lib2_3"), s"Expected lib2_3 in deps (direct dep), got: $deps")
  }

  test("deder publishLocal should publish exactly 12 files to custom folder (relative path)") {
    executeDederCommand(projectPath, "exec", "-m", "lib5", "-t", "publishLocal").out.text()
    val customRepoPath = projectPath / "out/local-repo" / "com/example/lib5_3/0.0.1-SNAPSHOT"
    assert(os.exists(customRepoPath), s"Expected custom local repo at $customRepoPath")
    val files = os.list(customRepoPath).map(_.last).sorted
    assertEquals(files, expectedPublishLocalFiles("lib5_3-0.0.1-SNAPSHOT").sorted,
      s"publishLocal should produce exactly 12 files (4 artifacts × 3 checksums), got: $files")
  }

  test("publishLocal should not be available on modules with publish = false") {
    val res = executeDederCommand(projectPath, "exec", "-m", "lib1", "-t", "publishLocal")
    assert(res.exitCode != 0, s"Expected non-zero exit code, got ${res.exitCode}")
    val output = res.out.text() + res.err.text()
    assert(output.contains("No 'publishLocal' tasks found"), s"Expected missing-task error, got: $output")
    assert(!os.exists(projectPath / "out/local-repo/com/example/lib1_3"), "lib1 must not be published")
  }

  test("deder jar should contain custom manifest entries") {
    executeDederCommand(projectPath, "exec", "-t", "jar", "-m", "lib1").out.text()
    val jarPath = projectPath / ".deder/out/lib1/jar/lib1.jar"
    assert(os.exists(jarPath), s"JAR not found at $jarPath")
    val jarFile = new JarFile(jarPath.toIO)
    try {
      val manifest = jarFile.getManifest
      val mainAttrs = manifest.getMainAttributes
      assertEquals(mainAttrs.getValue("Implementation-Version"), "0.0.1-SNAPSHOT")
      assertEquals(mainAttrs.getValue("Implementation-Title"), "lib1")
      assertEquals(mainAttrs.getValue("Created-By"), "Deder build tool")
      assertEquals(mainAttrs.getValue("Manifest-Version"), "1.0")
    } finally {
      jarFile.close()
    }
  }

  test("javadocJar should document an API that uses compileOnlyDeps types") {
    // javadoc without the compile-only JARs fails, and its exit code is not checked: the JAR came out empty
    val res = executeDederCommand(projectPath, "exec", "-m", "lib6", "-t", "javadocJar")
    assertEquals(res.exitCode, 0, res.out.text() + res.err.text())
    val jarFile = new JarFile((projectPath / ".deder/out/lib6/javadocJar/lib6-javadoc.jar").toIO)
    try {
      val entries = jarFile.entries().asScala.map(_.getName).toSeq
      assert(entries.exists(_.endsWith("com/example/lib6/Lib6.html")), s"Expected docs for Lib6, got: $entries")
    } finally {
      jarFile.close()
    }
  }

  // --- isolated test: modifies deder.pkl (needs its own server) ---

  test("deder publishLocal should publish exactly 12 files to absolute custom folder") {
    val absoluteRepoDir = os.temp.dir()
    try {
      withTestProject("sample-projects/publish") { p =>
        // Rewrite lib5's deder.pkl to use the absolute path for this test
        val dederPklPath = p / "deder.pkl"
        val content = os.read(dederPklPath)
        os.write.over(dederPklPath, content.replace("\"out/local-repo\"", s""""${absoluteRepoDir}""""))
        val res = executeDederCommand(p, "exec", "-m", "lib5", "-t", "publishLocal")
        assertEquals(res.exitCode, 0, res.out.text() + res.err.text())
        val customRepoPath = absoluteRepoDir / "com/example/lib5_3/0.0.1-SNAPSHOT"
        assert(os.exists(customRepoPath), s"Expected custom local repo at $customRepoPath")
        val files = os.list(customRepoPath).map(_.last).sorted
        assertEquals(files, expectedPublishLocalFiles("lib5_3-0.0.1-SNAPSHOT").sorted,
          s"publishLocal should produce exactly 12 files (4 artifacts × 3 checksums), got: $files")
      }
    } finally {
      os.remove.all(absoluteRepoDir)
    }
  }

  // --- isolated test: uses a different fixture ---

  test("publish with incomplete POM settings for Sonatype Central should fail with all missing fields listed") {
    withTestProject("sample-projects/publish-sonatype-incomplete") { projectPath =>
      val result = executeDederCommand(projectPath, "exec", "-m", "lib1", "-t", "publish")
      assert(result.exitCode != 0, s"Expected non-zero exit code, got ${result.exitCode}")
      val err = result.err.text()
      assert(err.contains("Invalid POM settings for module 'lib1'"), s"Error should mention module, got: $err")
      assert(err.contains("description"), s"Error should mention missing description, got: $err")
      assert(err.contains("url"), s"Error should mention missing url, got: $err")
      assert(err.contains("licenses"), s"Error should mention missing licenses, got: $err")
      assert(err.contains("developers"), s"Error should mention missing developers, got: $err")
      assert(err.contains("scm.url"), s"Error should mention missing scm.url, got: $err")
      assert(err.contains("scm.connection"), s"Error should mention missing scm.connection, got: $err")
    }
  }

  test("stable publish for Sonatype Central should reject a snapshot dependency before upload") {
    withTestProject("sample-projects/publish-sonatype-snapshot-dependency") { projectPath =>
      val result = executeDederCommand(projectPath, "exec", "-m", "stable-lib", "-t", "publish")
      assert(result.exitCode != 0, s"Expected non-zero exit code, got ${result.exitCode}")
      val err = result.err.text()
      assert(
        err.contains("Dependencies to SNAPSHOT versions not allowed") &&
          err.contains("'com.example:snapshot-dependency_3:1.0.0-SNAPSHOT'"),
        s"Error should identify the snapshot dependency, got: $err"
      )
      assert(!err.contains("Missing credentials"), s"Validation should run before credential resolution, got: $err")
    }
  }

  private def expectedPublishLocalFiles(baseName: String): Seq[String] =
    for { art <- Seq(".jar", "-sources.jar", "-javadoc.jar", ".pom")
          suf <- Seq("", ".md5", ".sha1")
    } yield s"$baseName$art$suf"
}
