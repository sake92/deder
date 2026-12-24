package ba.sake.deder.publish

import scala.jdk.CollectionConverters.*
import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import ba.sake.deder.config.DederProject.PomSettings as PklPomSettings
import ba.sake.deder.deps.Dependency

class PomGeneratorSuite extends munit.FunSuite {

  private val pomSettings = new PklPomSettings(
    "com.example",
    "lib",
    "1.0.0",
    "Lib",
    "A library",
    "https://example.com",
    java.util.List.of(),
    java.util.List.of(),
    null
  )

  test("exclusions of a dependency are published") {
    val dependencies = Seq(
      Dependency.make("com.lihaoyi::os-lib:0.11.4,exclude=com.lihaoyi%%geny,exclude=org.foo%bar", "3.3.6"),
      Dependency.make("com.lihaoyi::pprint:0.9.0", "3.3.6")
    )
    val pom = PomGenerator.generate("com.example", "lib", "1.0.0", dependencies, pomSettings, Seq.empty)
    val model = new MavenXpp3Reader().read(new java.io.StringReader(pom))
    assertEquals(
      model.getDependencies.asScala.toSeq.map(d =>
        d.getArtifactId -> d.getExclusions.asScala.toSeq.map(e => s"${e.getGroupId}:${e.getArtifactId}")
      ),
      Seq("os-lib_3" -> Seq("com.lihaoyi:geny_3", "org.foo:bar"), "pprint_3" -> Seq.empty)
    )
  }
}
