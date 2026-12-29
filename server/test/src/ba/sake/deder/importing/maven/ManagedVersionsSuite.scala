package ba.sake.deder.importing.maven

import munit.FunSuite
import ba.sake.deder.core.{ProjectContext, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.deps.Dependency

class ManagedVersionsSuite extends FunSuite {

  private val dir = FunFixture[os.Path](
    setup = _ => os.temp.dir(prefix = "deder-maven-managed-"),
    teardown = os.remove.all(_)
  )

  private def dep(coordinate: String, extra: String = ""): String = {
    val Array(org, name, version) = coordinate.split(":", 3): @unchecked
    val versionXml = if version.isEmpty then "" else s"<version>$version</version>"
    s"<dependency><groupId>$org</groupId><artifactId>$name</artifactId>$versionXml$extra</dependency>"
  }

  private def bomImport(coordinate: String): String = dep(coordinate, "<type>pom</type><scope>import</scope>")

  private def managed(deps: String*): String =
    deps.mkString("<dependencyManagement><dependencies>", "", "</dependencies></dependencyManagement>")

  private def deps(ds: String*): String = ds.mkString("<dependencies>", "", "</dependencies>")

  /** A module as Maven would print it in the effective POM. */
  private def effective(root: os.Path, name: String, body: String, packaging: String = "jar"): String =
    s"""<project><groupId>com.example</groupId><artifactId>$name</artifactId><version>1.0</version>
       |<packaging>$packaging</packaging>$body
       |<build><directory>${root / name / "target"}</directory></build></project>""".stripMargin

  private def writePom(root: os.Path, name: String, body: String): Unit =
    os.write(root / name / "pom.xml", s"<project><artifactId>$name</artifactId>$body</project>", createFolders = true)

  private def parent(org: String, name: String, version: String, relativePath: String): String =
    s"<parent><groupId>$org</groupId><artifactId>$name</artifactId><version>$version</version>" +
      s"<relativePath>$relativePath</relativePath></parent>"

  private def bom(coordinate: String, entries: String*): (String, String) =
    coordinate -> s"<project><artifactId>bom</artifactId>${managed(entries*)}</project>"

  /** Imports with BOMs that are "in a repository", returns the build file and the warnings. */
  private def importBuild(root: os.Path, boms: Map[String, String], projects: String*): (String, Seq[String]) = {
    val warnings = Seq.newBuilder[String]
    val logger = new ServerNotificationsLogger({
      case l: ServerNotification.Log if l.level == ServerNotification.LogLevel.WARNING => warnings += l.message
      case _                                                                          => ()
    })
    val importer = new MavenImporter(
      logger,
      (cmd, _) => {
        val xml = cmd.collectFirst { case s"-Dartifact=$bom" => bom } match {
          case None         => Some(projects.mkString("<projects>", "", "</projects>"))
          case Some(wanted) => boms.get(wanted)
        }
        val out = cmd.collectFirst { case s"-Doutput=$path" => os.Path(path) }.get
        xml.foreach(os.write.over(out, _))
        if xml.isDefined then 0 else 1
      }
    )
    val pkl = ProjectContext.run(ProjectContext(root))(importer.doImport())
    (pkl, warnings.result())
  }

  private def assertContains(pkl: String, part: String)(using munit.Location): Unit =
    assert(pkl.contains(part), s"Expected:\n$part\nin:\n$pkl")

  dir.test("BOMs come from imports and the external parent, the other managed versions are forced") { root =>
    writePom(
      root,
      "parent",
      parent("org.boot", "boot-parent", "3.0", "") + managed(bomImport("org.aws:bom:${aws.version}"), dep("org.x:own:1.0"))
    )
    val versions = managed(
      dep("org.x:own:1.0"),
      dep("org.aws:s3:2.0"),
      dep("org.boot:web:3.0"),
      dep("org.boot:yaml:2.9"), // a property of the parent is overridden
      dep("org.boot:test:3.0", "<scope>test</scope>"),
      dep("com.example:core:1.0")
    )
    val props = "<properties><aws.version>2.0</aws.version></properties>"
    val modules = Seq("core", "app").map { m =>
      writePom(root, m, parent("com.example", "parent", "1.0", "../parent"))
      val exclusion = "<exclusions><exclusion><groupId>a</groupId><artifactId>b</artifactId></exclusion></exclusions>"
      effective(root, m, props + versions + deps(dep("org.boot:web:3.0", exclusion), dep(s"org.y:$m:1.0")))
    }
    val boms = Map(
      bom("org.aws:bom:2.0", dep("org.aws:s3:2.0")),
      bom(
        "org.boot:boot-parent:3.0",
        dep("org.boot:web:3.0"),
        dep("org.boot:yaml:2.0"),
        dep("org.boot:test:3.0", "<scope>test</scope>")
      )
    )
    val (pkl, warnings) = importBuild(root, boms, modules*)
    // shared, because both modules have the same ones
    assertContains(
      pkl,
      """local const boms: Listing<String> = new {
        |  "org.aws:bom:2.0"
        |  "org.boot:boot-parent:3.0"
        |}
        |
        |local const managedVersions: Listing<String> = new {
        |  "org.x:own:1.0"
        |  "org.boot:yaml:2.9"
        |}
        |""".stripMargin
    )
    assertContains(
      pkl,
      """    bomDeps = boms
        |    forcedVersions = managedVersions
        |    deps {
        |      "org.boot:web,exclude=a%b"
        |      "org.y:core:1.0"
        |    }
        |""".stripMargin
    )
    assertEquals(warnings, Seq.empty)
    // such a declaration is valid
    assertEquals(Dependency.make("org.boot:web,exclude=a%b", "3.9.0").applied.version, "")
  }

  dir.test("a BOM that is a module of the build is replaced with the BOMs it imports") { root =>
    writePom(root, "own-bom", managed(bomImport("org.aws:bom:2.0"), dep("org.x:own:1.0")))
    writePom(root, "app", managed(bomImport("com.example:own-bom:1.0")))
    val versions = managed(dep("org.x:own:1.0"), dep("org.aws:s3:2.0"))
    val (pkl, _) = importBuild(
      root,
      Map(bom("org.aws:bom:2.0", dep("org.aws:s3:2.0"))),
      effective(root, "own-bom", versions, "pom"),
      effective(root, "app", versions)
    )
    assertContains(
      pkl,
      """    bomDeps {
        |      "org.aws:bom:2.0"
        |    }
        |    forcedVersions {
        |      "org.x:own:1.0"
        |    }
        |""".stripMargin
    )
  }

  dir.test("versions of a BOM that can't be read are forced") { root =>
    writePom(root, "app", managed(bomImport("org.aws:bom:2.0")))
    val (pkl, warnings) =
      importBuild(root, Map.empty, effective(root, "app", managed(dep("org.aws:s3:2.0")) + deps(dep("org.aws:s3:2.0"))))
    assertContains(pkl, "    forcedVersions {\n      \"org.aws:s3:2.0\"\n    }\n    deps {\n      \"org.aws:s3:2.0\"\n    }")
    assert(!pkl.contains("bomDeps"), pkl)
    assertEquals(warnings.size, 1)
    assert(warnings.head.startsWith("Could not read org.aws:bom:2.0"), warnings.head)
  }

  dir.test("a declared version wins over the managed one, only in the module that declares it") { root =>
    val versions = managed(dep("org.x:lib:2.0"))
    Seq("core", "app").foreach(writePom(root, _, managed(bomImport("org.x:bom:2.0"))))
    val (pkl, _) = importBuild(
      root,
      Map(bom("org.x:bom:2.0", dep("org.x:lib:2.0"))),
      effective(root, "core", versions + deps(dep("org.x:lib:1.0"))),
      effective(root, "app", versions + deps(dep("com.example:core:1.0")))
    )
    val Array(core, app) = pkl.split("local const app = "): @unchecked
    assertContains(core, "forcedVersions {\n      \"org.x:lib:1.0\"")
    // it would get 1.0 from core otherwise
    assertContains(app, "forcedVersions {\n      \"org.x:lib:2.0\"")
  }

  dir.test("the Scala library, version ranges and exclusions can't be forced") { root =>
    val exclusion = "<exclusions><exclusion><groupId>a</groupId><artifactId>b</artifactId></exclusion></exclusions>"
    val scala = dep("org.scala-lang:scala-library:2.13.16")
    val versions =
      managed(scala, dep("org.x:lib_2.13:1.0"), dep("org.x:range:[1.0,2.0)"), dep("org.x:excluding:1.0", exclusion))
    val (pkl, warnings) = importBuild(root, Map.empty, effective(root, "app", versions + deps(scala)))
    assertContains(pkl, "forcedVersions {\n      \"org.x::lib:1.0\"\n      \"org.x:excluding:1.0\"\n    }")
    assertEquals(warnings.size, 2, warnings)
  }
}
