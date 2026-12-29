package ba.sake.deder

import scala.jdk.CollectionConverters.*
import org.apache.maven.model.io.xpp3.MavenXpp3Reader

class PublishBomIntegrationSuite extends BaseIntegrationSuite {

  test("a BOM module publishes only a POM, with the versions of its modules") {
    withTestProject("sample-projects/publish-bom") { projectPath =>
      def publishBom() = {
        val res = executeDederCommand(projectPath, "exec", "-t", "publishLocal", "-m", "bom")
        (res.exitCode, res.out.text() + res.err.text())
      }
      def managed(version: String) = {
        val dir = projectPath / "local-repo/com/example/my-bom" / version
        assertEquals(os.list(dir).map(_.last).filterNot(_.matches(".*\\.(md5|sha1)")), Seq(s"my-bom-$version.pom"))
        val pom = new MavenXpp3Reader().read(new java.io.StringReader(os.read(dir / s"my-bom-$version.pom")))
        assertEquals(pom.getPackaging, "pom")
        assertEquals(pom.getDependencies.asScala.toSeq, Seq.empty)
        pom.getDependencyManagement.getDependencies.asScala.toSeq.map(d => (d.getArtifactId, d.getVersion, d.getScope))
      }
      def expected(version: String) = Seq(
        ("core", version, null),
        ("api_2.13", version, null),
        ("api_3", version, null),
        ("api_sjs1_3", version, null),
        ("slf4j-api", "2.0.17", null),
        ("jackson-bom", "2.18.2", "import")
      )

      val (exitCode, out) = publishBom()
      assertEquals(exitCode, 0, out)
      assertEquals(managed("1.2.3"), expected("1.2.3"))
      assert(!os.exists(projectPath / ".deder/out/core/compile"), "listing a module must not compile it")

      val buildFile = projectPath / "deder.pkl"
      val build = os.read(buildFile)
      os.write.over(buildFile, build.replace("version = \"1.2.3\"", "version = \"1.2.4\""))
      val (newExitCode, newOut) = publishBom()
      assertEquals(newExitCode, 0, newOut)
      assertEquals(managed("1.2.4"), expected("1.2.4"))

      os.write.over(buildFile, build.replace("managedModules { core;", "managedModules { core; internal;"))
      val (unpublishedExitCode, unpublishedOut) = publishBom()
      assertNotEquals(unpublishedExitCode, 0)
      assert(unpublishedOut.contains("lists modules that are not published: 'internal'"), unpublishedOut)

      os.write.over(buildFile, build.replace("  id = \"bom\"", "  id = \"bom\"\n  moduleDeps { core }"))
      val (depsExitCode, depsOut) = publishBom()
      assertNotEquals(depsExitCode, 0)
      assert(depsOut.contains("can't have `deps` or `moduleDeps`"), depsOut)
    }
  }
}
