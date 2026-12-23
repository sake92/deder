package ba.sake.deder.importing.scalacli

import munit.FunSuite
import ba.sake.deder.{ProjectContext, ServerNotificationsLogger}
import ba.sake.deder.importing.DederPklRenderer

class ScalaCliImporterSuite extends FunSuite {

  private val dir = FunFixture[os.Path](_ => os.temp.dir(prefix = "deder-scala-cli-"), os.remove.all(_))

  private def dep(group: String, name: String, full: String, version: String) =
    ScalaCliDependency(group, ScalaCliArtifactId(name, full), version)

  private def write(root: os.Path, files: (String, String)*): Seq[os.Path] =
    files.map { (rel, content) =>
      val f = root / os.RelPath(rel)
      os.write.over(f, content, createFolders = true)
      f
    }

  test("formatDependency picks :, :: or ::: style from the full artifact name") {
    assertEquals(ScalaCliProject.formatDependency(dep("o", "pg", "pg", "1"), "3"), "o:pg:1")
    assertEquals(ScalaCliProject.formatDependency(dep("o", "os-lib", "os-lib_3", "1"), "3"), "o::os-lib:1")
    assertEquals(ScalaCliProject.formatDependency(dep("o", "foo", "foo_sjs1_3", "1"), "3"), "o::foo::1")
    assertEquals(ScalaCliProject.formatDependency(dep("o", "foo", "foo_native0.5_2.13", "1"), "2.13"), "o::foo::1")
    // a different Scala version than the module's stays explicit
    assertEquals(ScalaCliProject.formatDependency(dep("o", "foo", "foo_2.13", "1"), "3"), "o:foo_2.13:1")
  }

  dir.test("planMoves: main code to src/, tests to test/, directive-only files and files in place stay") { root =>
    val Seq(project, main, util, mainTest, srcTest, alreadyTest, alreadyMain) = write(
      root,
      "project.scala" -> "// header\n//> using scala 3.7.4\n\n/* a\n comment */\n",
      "Main.scala" -> "object Main",
      "util/Strings.scala" -> "object Strings",
      "Main.test.scala" -> "class MainTest",
      "src/a/B.test.scala" -> "class BTest",
      "test/CTest.scala" -> "class CTest",
      "src/D.scala" -> "object D"
    ): @unchecked
    assert(ScalaCliProject.onlyDirectives(project))
    assert(!ScalaCliProject.onlyDirectives(main))
    val moves = ScalaCliProject.planMoves(root, Seq(project, main, util, alreadyMain), Seq(mainTest, srcTest, alreadyTest))
    assertEquals(
      moves.map((from, to) => from.relativeTo(root).toString -> to.relativeTo(root).toString),
      Seq(
        "Main.scala" -> "src/Main.scala",
        "util/Strings.scala" -> "src/util/Strings.scala",
        "Main.test.scala" -> "test/Main.test.scala",
        "src/a/B.test.scala" -> "test/a/B.test.scala"
      )
    )
  }

  dir.test("analyze and render: deps without the test scope's copies, repositories, resources, a Scala.js module") {
    root =>
      write(root, "src/Main.scala" -> "object Main", "test/MainTest.scala" -> "class MainTest")
      val exported = ScalaCliExport(
        scalaVersion = "3.7.4",
        platform = "JS",
        scalaJsVersion = Some("1.20.1"),
        mainClass = Some("hello.Main"),
        scopes = Map(
          "main" -> ScalaCliScope(
            sources = Seq((root / "src/Main.scala").toString, (root / "notes.md").toString),
            scalacOptions = Seq("-deprecation"),
            dependencies = Seq(dep("com.lihaoyi", "upickle", "upickle_sjs1_3", "4.1.0")),
            resolvers = Seq("https://jitpack.io", "https://repo1.maven.org/maven2", "ivy:file:///home/u/.ivy2/local/[x]"),
            resourceDirs = Seq((root / "assets").toString)
          ),
          "test" -> ScalaCliScope(
            sources = Seq((root / "test/MainTest.scala").toString),
            dependencies = Seq(
              dep("com.lihaoyi", "upickle", "upickle_sjs1_3", "4.1.0"),
              dep("org.scalameta", "munit", "munit_sjs1_3", "1.1.1")
            ),
            resourceDirs = Seq((root / "assets").toString)
          )
        )
      )
      val project = ScalaCliProject.analyze(exported, root)
      assertEquals(project.moves, Seq.empty)
      assertEquals(project.warnings, Seq("Skipped notes.md: Deder builds only .scala and .java files"))
      assertEquals(
        ScalaCliProject.render(project),
        s"""amends "https://sake92.github.io/deder/config/${DederPklRenderer.DederVersion}/DederProject.pkl"
           |
           |repositories {
           |  new MavenRepository { url = "https://jitpack.io" }
           |}
           |
           |local const app = new ScalaJsModule {
           |  id = "${root.last}"
           |  root = "."
           |  scalaVersion = "3.7.4"
           |  scalaJsVersion = "1.20.1"
           |  mainClass = "hello.Main"
           |  scalacOptions {
           |    "-deprecation"
           |  }
           |  resources = new Listing {
           |    "assets"
           |  }
           |  deps {
           |    "com.lihaoyi::upickle::4.1.0"
           |  }
           |}
           |
           |local const appTest = (app.asTest()) {
           |  id = "${root.last}-test"
           |  sources = new Listing { "test" }
           |  resources = new Listing {}
           |  moduleDeps { app }
           |  deps {
           |    "org.scalameta::munit::1.1.1"
           |  }
           |}
           |
           |modules {
           |  app
           |  appTest
           |}
           |""".stripMargin
      )
  }

  dir.test("doImport lists the moves and stops without moveFiles, moves the files with it") { root =>
    val files = write(
      root,
      "project.scala" -> "//> using scala 3.7.4",
      "Main.scala" -> "object Main",
      "Main.test.scala" -> "class MainTest"
    )
    val exported =
      s"""{"scalaVersion":"3.7.4","platform":"JVM","scopes":{
         |"main":{"sources":["${files(0)}","${files(1)}"]},
         |"test":{"sources":["${files(2)}"]}}}""".stripMargin
    var commands = Seq.empty[Seq[String]]
    val importer = new ScalaCliImporter(
      new ServerNotificationsLogger(_ => ()),
      (cmd, _) => {
        commands = commands ++ Seq(cmd)
        cmd.collectFirst { case s"--output=$out" => os.write.over(os.Path(out) / "export.json", exported, createFolders = true) }
        0
      }
    )
    val err = intercept[IllegalStateException](ProjectContext.run(ProjectContext(root))(importer.doImport(moveFiles = false)))
    assert(err.getMessage.contains("Main.scala -> src/Main.scala"), err.getMessage)
    assert(err.getMessage.contains("Main.test.scala -> test/Main.test.scala"), err.getMessage)
    assert(os.exists(root / "Main.scala"), "nothing must move without moveFiles")
    assertEquals(commands.head.drop(1).take(2), Seq("--power", "export"))

    val pkl = ProjectContext.run(ProjectContext(root))(importer.doImport(moveFiles = true))
    assert(os.exists(root / "src/Main.scala") && os.exists(root / "test/Main.test.scala"))
    assert(os.exists(root / "project.scala"), "a file with only directives stays")
    assert(!os.exists(root / "Main.scala"))
    assert(pkl.contains("""sources = new Listing { "test" }"""), pkl)
  }
}
