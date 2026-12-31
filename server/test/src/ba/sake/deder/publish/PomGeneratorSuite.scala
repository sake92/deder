package ba.sake.deder.publish

import scala.jdk.CollectionConverters.*
import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import ba.sake.deder.config.DederProject.{PomDeveloper, PomSettings as PklPomSettings, VersionScheme}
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
    null,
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

  test("versionScheme is published as the property that sbt reads") {
    def properties(settings: PklPomSettings) = {
      val pom = PomGenerator.generate("com.example", "lib", "1.0.0", Seq.empty, settings, Seq.empty)
      new MavenXpp3Reader().read(new java.io.StringReader(pom)).getProperties.asScala.toMap
    }
    assertEquals(properties(pomSettings), Map.empty)
    assertEquals(
      properties(pomSettings.withVersionScheme(VersionScheme.EARLY_SEMVER)),
      Map("info.versionScheme" -> "early-semver")
    )
  }

  test("developers are published without the properties they don't have") {
    val settings = pomSettings.withDevelopers(java.util.List.of(new PomDeveloper(null, "No Email", null)))
    val pom = PomGenerator.generate("com.example", "lib", "1.0.0", Seq.empty, settings, Seq.empty)
    assert(clue(pom.replaceAll("\\s+", "")).contains("<developer><name>NoEmail</name></developer>"))
  }

  test("classifier and type of a dependency are published") {
    val dependencies = Seq(
      Dependency.make("org.lwjgl:lwjgl:3.3.4", "3.3.6"),
      Dependency.make("org.lwjgl:lwjgl:3.3.4,classifier=natives-linux", "3.3.6"),
      Dependency.make("org.foo:bar:1.0.0,classifier=dist,type=zip,ext=zip", "3.3.6"),
      Dependency.make("org.foo:baz:1.0.0,ext=zip", "3.3.6")
    )
    val pom = PomGenerator.generate("com.example", "lib", "1.0.0", dependencies, pomSettings, Seq.empty)
    val model = new MavenXpp3Reader().read(new java.io.StringReader(pom))
    assertEquals(
      model.getDependencies.asScala.toSeq.map(d => (d.getArtifactId, Option(d.getClassifier), d.getType)),
      Seq(
        ("lwjgl", None, "jar"),
        ("lwjgl", Some("natives-linux"), "jar"),
        ("bar", Some("dist"), "zip"),
        ("baz", None, "zip")
      )
    )
  }

  test("compile-only dependencies are published as provided, unless they are also normal ones") {
    val pom = PomGenerator.generate(
      "com.example", "lib", "1.0.0", Seq(Dependency.make("org.foo:both:1.0", "3.3.6")), pomSettings, Seq.empty,
      providedDependencies = Seq(Dependency.make("org.foo:both:1.0", "3.3.6"), Dependency.make("org.foo::api:2.0", "3.3.6"))
    )
    val model = new MavenXpp3Reader().read(new java.io.StringReader(pom))
    assertEquals(
      model.getDependencies.asScala.toSeq.map(d => (d.getArtifactId, d.getVersion, Option(d.getScope))),
      Seq(("both", "1.0", None), ("api_3", "2.0", Some("provided")))
    )
  }

  test("BOMs are imported in the published POM") {
    val dependencies = Seq(Dependency.make("org.example:lib:2.0", "3.3.6"))
    def model(boms: Seq[String]) = {
      val pom = PomGenerator.generate("com.example", "lib", "1.0.0", dependencies, pomSettings, Seq.empty, boms)
      new MavenXpp3Reader().read(new java.io.StringReader(pom))
    }
    assertEquals(
      model(Seq("org.example:bom:1.0")).getDependencyManagement.getDependencies.asScala.toSeq
        .map(d => (d.getGroupId, d.getArtifactId, d.getVersion, d.getType, d.getScope)),
      Seq(("org.example", "bom", "1.0", "pom", "import"))
    )
    assertEquals(model(Seq.empty).getDependencyManagement, null)
  }

  test("forced versions are managed in the published POM, before the BOMs") {
    val pom = PomGenerator.generate(
      "com.example", "lib", "1.0.0", Seq.empty, pomSettings, Seq.empty,
      boms = Seq("org.example:bom:1.0"),
      forcedVersions = Seq("org.example:core:3.0")
    )
    val model = new MavenXpp3Reader().read(new java.io.StringReader(pom))
    assertEquals(
      model.getDependencyManagement.getDependencies.asScala.toSeq
        .map(d => (d.getArtifactId, d.getVersion, d.getType, Option(d.getScope))),
      Seq(("core", "3.0", "jar", None), ("bom", "1.0", "pom", Some("import")))
    )
  }
}
