package ba.sake.deder

import java.util.jar.{JarOutputStream, Manifest}
import scala.jdk.CollectionConverters.*
import org.apache.maven.model.io.xpp3.MavenXpp3Reader

class BomIntegrationSuite extends BaseIntegrationSuite {

  test("the published POM has the forced versions that are used, and compile-only dependencies as provided") {
    withTestProject("sample-projects/bom") { projectPath =>
      val repo = projectPath / "local-repo"
      Seq("1.0", "2.0").foreach(v => publish(repo, "core", v, ""))
      publish(repo, "greeter", "1.0", s"<dependencies>${dependency("core", "1.0")}</dependencies>")
      publish(repo, "annotations", "1.0", "")
      val buildFile = projectPath / "deder.pkl"
      os.write.over(
        buildFile,
        os.read(buildFile)
          .replace("__LOCAL_REPO_URL__", repo.toNIO.toUri.toString)
          .replace("\"com.example:bom:1.0\"", "")
          .replace("\"com.example:greeter\"", "\"com.example:greeter:1.0\"")
          .replace(
            "  publish = true",
            """  compileOnlyDeps { "com.example:annotations:1.0" }
              |  forcedVersions { "com.example:core:2.0"; "com.example:not-used:1.0"; "com.example:annotations:1.0" }
              |  publish = true""".stripMargin
          )
      )
      val res = executeDederCommand(projectPath, "exec", "-t", "publishArtifacts", "-m", "lib")
      assert(res.exitCode == 0, res.out.text() + res.err.text())
      val pom = new MavenXpp3Reader().read(
        new java.io.StringReader(os.read(projectPath / ".deder/out/lib/publishArtifacts/artifacts/lib-0.0.1.pom"))
      )
      assertEquals(
        pom.getDependencies.asScala.toSeq.map(d => (d.getArtifactId, d.getVersion, Option(d.getScope))),
        Seq(("greeter", "1.0", None), ("annotations", "1.0", Some("provided")))
      )
      assertEquals(
        pom.getDependencyManagement.getDependencies.asScala.toSeq.map(d => d.getArtifactId -> d.getVersion),
        Seq("core" -> "2.0")
      )
    }
  }

  test("a BOM provides versions for its module, the modules that depend on it, and the published POM; forced versions win") {
    withTestProject("sample-projects/bom") { projectPath =>
      val repo = projectPath / "local-repo"
      // greeter depends on the core of the same version, the BOM mixes them
      Seq("1.0", "2.0", "3.0").foreach { v =>
        publish(repo, "core", v, "")
        publish(repo, "greeter", v, s"<dependencies>${dependency("core", v)}</dependencies>")
      }
      publishBom(repo, "1.0", dependency("greeter", "2.0") + dependency("core", "1.0"))
      publishBom(repo, "1.1", dependency("greeter", "3.0") + dependency("core", "2.0"))
      val buildFile = projectPath / "deder.pkl"
      os.write.over(buildFile, os.read(buildFile).replace("__LOCAL_REPO_URL__", repo.toNIO.toUri.toString))

      def tree(module: String): String = {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "depsTree", "-m", module)
        val out = res.out.text() + res.err.text()
        assert(res.exitCode == 0, out)
        out
      }
      Seq("lib", "app").foreach { module =>
        val out = tree(module)
        assert(out.contains("com.example:greeter:2.0 "), out)
        assert(out.contains("com.example:core:1.0 "), out)
      }

      val res = executeDederCommand(projectPath, "exec", "-t", "publishArtifacts", "-m", "lib")
      assert(res.exitCode == 0, res.out.text() + res.err.text())
      val pom = new MavenXpp3Reader().read(
        new java.io.StringReader(os.read(projectPath / ".deder/out/lib/publishArtifacts/artifacts/lib-0.0.1.pom"))
      )
      assertEquals(pom.getDependencies.asScala.toSeq.map(d => d.getArtifactId -> d.getVersion), Seq("greeter" -> "2.0"))
      assertEquals(
        pom.getDependencyManagement.getDependencies.asScala.toSeq.map(d => (d.getArtifactId, d.getVersion, d.getScope)),
        Seq(("bom", "1.0", "import"))
      )

      // changing only the BOM is enough
      os.write.over(buildFile, os.read(buildFile).replace("com.example:bom:1.0", "com.example:bom:1.1"))
      val out = tree("app")
      assert(out.contains("com.example:greeter:3.0 "), out)
      assert(out.contains("com.example:core:2.0 "), out)

      // forced versions win over the BOM, also in the modules that depend on this one, which can force their own
      val withBom = os.read(buildFile)
      val libForced = withBom.replace("  bomDeps {", "  forcedVersions { \"com.example:core:1.0\" }\n  bomDeps {")
      os.write.over(buildFile, libForced)
      Seq("lib", "app").foreach { module =>
        val forcedOut = tree(module)
        assert(forcedOut.contains("com.example:greeter:3.0 "), forcedOut)
        assert(forcedOut.contains("com.example:core:1.0 "), forcedOut)
      }
      os.write.over(
        buildFile,
        libForced.replace("  id = \"app\"", "  id = \"app\"\n  forcedVersions { \"com.example:core:3.0\" }")
      )
      assert(tree("app").contains("com.example:core:3.0 "))
      assert(tree("lib").contains("com.example:core:1.0 "))

      os.write.over(buildFile, withBom)
      assert(tree("app").contains("com.example:core:2.0 "))
    }
  }

  test("the runtime classpath has one version of a library that modules want in different versions") {
    withTestProject("sample-projects/bom") { projectPath =>
      val repo = projectPath / "local-repo"
      Seq("1.0", "2.0").foreach(v => publish(repo, "core", v, ""))
      val buildFile = projectPath / "deder.pkl"
      val build = os
        .read(buildFile)
        .replace("__LOCAL_REPO_URL__", repo.toNIO.toUri.toString)
        .replace("\"com.example:bom:1.0\"", "")
        .replace("\"com.example:greeter\"", "\"com.example:core:1.0\"")
      def coreJars(module: String): Seq[String] = {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "runClasspath", "-m", module)
        val out = res.out.text() + res.err.text()
        assert(res.exitCode == 0, out)
        "core-[0-9.]+\\.jar".r.findAllIn(out).toSeq.distinct
      }
      Seq("deps { \"com.example:core:2.0\" }" -> "2.0", "" -> "1.0").foreach { (appConfig, expected) =>
        os.write.over(buildFile, build.replace("  id = \"app\"", s"  id = \"app\"\n  $appConfig"))
        assertEquals(coreJars("app"), Seq(s"core-$expected.jar"))
        assertEquals(coreJars("lib"), Seq("core-1.0.jar"))
      }
      // a forced older version
      val libWants2 = build.replace("core:1.0", "core:2.0")
      os.write.over(
        buildFile,
        libWants2.replace("  id = \"app\"", "  id = \"app\"\n  forcedVersions { \"com.example:core:1.0\" }")
      )
      assertEquals(coreJars("app"), Seq("core-1.0.jar"))
      assertEquals(coreJars("lib"), Seq("core-2.0.jar"))
    }
  }

  private def dependency(name: String, version: String): String =
    s"<dependency><groupId>com.example</groupId><artifactId>$name</artifactId><version>$version</version></dependency>"

  private def publishBom(repo: os.Path, version: String, managed: String): Unit =
    writePom(
      repo, "bom", version, "pom", s"<dependencyManagement><dependencies>$managed</dependencies></dependencyManagement>"
    )

  private def publish(repo: os.Path, name: String, version: String, body: String): Unit = {
    writePom(repo, name, version, "jar", body)
    val jar = repo / "com/example" / name / version / s"$name-$version.jar"
    new JarOutputStream(os.write.outputStream(jar), new Manifest()).close()
  }

  private def writePom(repo: os.Path, name: String, version: String, packaging: String, body: String): Unit =
    os.write(
      repo / "com/example" / name / version / s"$name-$version.pom",
      s"""<project>
         |  <modelVersion>4.0.0</modelVersion>
         |  <groupId>com.example</groupId>
         |  <artifactId>$name</artifactId>
         |  <version>$version</version>
         |  <packaging>$packaging</packaging>
         |  $body
         |</project>""".stripMargin,
      createFolders = true
    )
}
