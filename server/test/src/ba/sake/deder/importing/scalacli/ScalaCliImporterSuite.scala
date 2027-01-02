package ba.sake.deder.importing.scalacli

import munit.FunSuite
import ba.sake.deder.importing.common.DederPklRenderer
import ba.sake.deder.core.{ProjectContext, ServerNotificationsLogger}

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

  dir.test("planMoves: tests in src/test/ lose the test and scala directories, unless paths would clash") { root =>
    val tests = write(
      root,
      "src/test/scala/a/ATest.scala" -> "class ATest",
      "src/test/java/a/BTest.java" -> "class BTest {}",
      "src/test/CTest.scala" -> "class CTest",
      "src/test/scala/Same.scala" -> "class Same1",
      "src/test/Same.scala" -> "class Same2",
      "src/test/scala/Taken.scala" -> "class Taken1",
      "test/Taken.scala" -> "class Taken2"
    )
    assertEquals(
      ScalaCliProject.planMoves(root, Seq.empty, tests).map((from, to) => from.relativeTo(root).toString -> to.relativeTo(root).toString),
      Seq(
        "src/test/scala/a/ATest.scala" -> "test/a/ATest.scala",
        "src/test/java/a/BTest.java" -> "test/a/BTest.java",
        "src/test/CTest.scala" -> "test/CTest.scala",
        "src/test/scala/Same.scala" -> "test/test/scala/Same.scala",
        "src/test/Same.scala" -> "test/test/Same.scala",
        "src/test/scala/Taken.scala" -> "test/test/scala/Taken.scala"
      )
    )
  }

  dir.test("analyze warns about the Java version and buildInfo") { root =>
    def warnings(directives: String) = {
      write(root, "project.scala" -> directives)
      val scope = ScalaCliScope(sources = Seq((root / "project.scala").toString))
      ScalaCliProject.analyze(ScalaCliExport("3.7.4", scopes = Map("main" -> scope)), root).warnings
    }
    val both = warnings("//> using jvm temurin:17\n//> using buildInfo\n")
    assertEquals(both.size, 2)
    assertEquals(warnings("//> using jvm \"17\"").size, 1)
    assert(clue(both(0)).contains("temurin:17") && both(0).contains("javaHome"))
    assert(clue(both(1)).contains("BuildInfo"))
    assertEquals(warnings("//> using scala 3.7.4\n//> using buildInfo false\n"), Seq.empty)
  }

  dir.test("imports compiler plugins, and the directives that the export leaves out") { root =>
    val Seq(project, main, testFile, _) = write(
      root,
      "project.scala" ->
        """//> using javaOpt -Xmx256m, "-Dq=a b"
          |//> using java-prop my.prop=hello
          |//> using javacOptions -Xlint:all
          |//> using test.javaOpt -Dt=1
          |//> using dep "org.typelevel::cats-effect:3.5.7,exclude=org.typelevel%%cats-effect-std"
          |//> using dep com.github.luben:zstd-jni:1.5.6-9,classifier=linux_amd64,url=https://x.com/a.jar
          |//> using jars lib/a.jar lib/missing.jar
          |//> using publish.name foo
          |//> using packaging.output out.jar
          |""".stripMargin,
      "src/Main.scala" -> "object Main",
      "test/MainTest.scala" -> "//> using javaProp onlyInTests\nclass MainTest",
      "lib/a.jar" -> ""
    ): @unchecked
    val plugin = dep("org.typelevel", "kind-projector", "kind-projector_2.13.16", "0.13.3")
    val deps = Seq(
      dep("org.typelevel", "cats-effect", "cats-effect_2.13", "3.5.7"),
      dep("com.github.luben", "zstd-jni", "zstd-jni", "1.5.6-9")
    )
    val exported = ScalaCliExport(
      scalaVersion = "2.13.16",
      scopes = Map(
        "main" -> ScalaCliScope(
          sources = Seq(project.toString, main.toString),
          scalacOptions = Seq("-deprecation"),
          scalaCompilerPlugins = Seq(plugin),
          dependencies = deps
        ),
        "test" -> ScalaCliScope(
          sources = Seq(testFile.toString),
          scalacOptions = Seq("-deprecation", "-Xlint"),
          scalaCompilerPlugins = Seq(plugin),
          dependencies = deps ++ Seq(dep("org.scalameta", "munit", "munit_2.13", "1.1.1"))
        )
      )
    )
    val result = ScalaCliProject.analyze(exported, root)
    assertEquals(
      result.warnings,
      Seq(
        "Left out `url=https://x.com/a.jar` of the dependency com.github.luben:zstd-jni:1.5.6-9",
        "Left out the JAR lib/missing.jar: it must be a file in the project",
        "Left out directives that can't be imported: `publish.name`, `packaging.output`. See if you need something similar in deder.pkl."
      )
    )
    assertEquals(
      ScalaCliProject.render(result),
      s"""amends "@deder/DederProject.pkl"
         |
         |local const app = new ScalaModule {
         |  id = "${root.last}"
         |  root = "."
         |  scalaVersion = "2.13.16"
         |  scalacOptions {
         |    "-deprecation"
         |  }
         |  scalacPluginDeps {
         |    "org.typelevel:kind-projector_2.13.16:0.13.3"
         |  }
         |  javacOptions {
         |    "-Xlint:all"
         |  }
         |  jvmOptions {
         |    "-Xmx256m"
         |    "-Dq=a b"
         |    "-Dmy.prop=hello"
         |  }
         |  resources = new Listing {}
         |  deps {
         |    "org.typelevel::cats-effect:3.5.7,exclude=org.typelevel%%cats-effect-std"
         |    "com.github.luben:zstd-jni:1.5.6-9,classifier=linux_amd64"
         |  }
         |  jars {
         |    "lib/a.jar"
         |  }
         |}
         |
         |local const appTest = (app.asTest()) {
         |  id = "${root.last}-test"
         |  sources = new Listing { "test" }
         |  resources = new Listing {}
         |  scalacOptions = new Listing {
         |    "-deprecation"
         |    "-Xlint"
         |  }
         |  jvmOptions {
         |    "-Dt=1"
         |    "-DonlyInTests"
         |  }
         |  moduleDeps { app }
         |  deps {
         |    "org.scalameta::munit:1.1.1"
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

  dir.test("imports jsModuleKind") { root =>
    def moduleKind(directive: String) = {
      val Seq(main) = write(root, "src/Main.scala" -> s"$directive\nobject Main"): @unchecked
      val exported = ScalaCliExport("3.7.4", platform = "JS", scopes = Map("main" -> ScalaCliScope(sources = Seq(main.toString))))
      ScalaCliProject.analyze(exported, root)
    }
    assert(clue(ScalaCliProject.render(moduleKind("//> using jsModuleKind es"))).contains("""moduleKind = "es-module""""))
    assertEquals(moduleKind("//> using jsModuleKind es").warnings, Seq.empty)
    assert(clue(moduleKind("//> using jsModuleKind other").warnings).exists(_.contains("`jsModuleKind`")))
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
        s"""amends "@deder/DederProject.pkl"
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
