package ba.sake.deder

import coursierapi.error.{DownloadingArtifactsError, SimpleResolutionError}
import scala.jdk.CollectionConverters.*
import ba.sake.deder.core.*

class BuildProblemsSuite extends munit.FunSuite {

  private val dir = FunFixture[os.Path](_ => os.temp.dir(prefix = "deder-build-problems-"), os.remove.all(_))

  private val pkl =
    """amends "https://sake92.github.io/deder/config/early-access/DederProject.pkl"
      |
      |local const a = new JavaModule {
      |  id = "a"
      |  deps {
      |    "org.mockito:mockito-core:5.25.0"
      |    "com.example.nope::nope-lib:1.0,exclude=org.x%y"
      |  }
      |}
      |modules {
      |  a
      |}
      |""".stripMargin

  private def resolutionError(msg: String) = SimpleResolutionError.of(msg)

  dir.test("an unresolvable dependency points at its string in deder.pkl, Scala suffix included") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    val err = resolutionError(
      """Error downloading com.example.nope:nope-lib_3:1.0
        |  not found: https://repo1.maven.org/maven2/com/example/nope/nope-lib_3/1.0/nope-lib_3-1.0.pom""".stripMargin
    )
    val problems = BuildProblems.dependencyProblems(err, "a", Seq(file))
    assertEquals(problems.size, 1)
    val p = problems.head
    assertEquals((p.file, p.line), (file, 6))
    assertEquals(os.read.lines(file)(6).substring(p.startColumn, p.endColumn), "\"com.example.nope::nope-lib:1.0,exclude=org.x%y\"")
    assert(p.message.startsWith("Can't resolve com.example.nope:nope-lib_3:1.0\n"), p.message)
    assert(p.message.contains("not found: https://repo1.maven.org"), p.message)
    assertEquals(p.moduleIds, Seq("a"))
  }

  dir.test("several failed dependencies, one of them transitive") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    val err = resolutionError(
      """Error downloading com.example.nope:nope-lib_3:1.0
        |  not found: x
        |Error downloading net.other:deep:2.0
        |  not found: y""".stripMargin
    )
    val problems = BuildProblems.dependencyProblems(err, "a", Seq(file))
    assertEquals(problems.map(_.line), Seq(6, 0))
    assert(problems(1).message.startsWith("Can't resolve net.other:deep:2.0 (transitive)"), problems(1).message)
  }

  dir.test("a JAR that fails to download is found by its name and version") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    val err = DownloadingArtifactsError.of(
      Map("file:///home/u/.m2/repository/org/mockito/mockito-core/5.25.0/mockito-core-5.25.0.jar" -> "not found").asJava
    )
    val problems = BuildProblems.dependencyProblems(err, "a", Seq(file))
    assertEquals(problems.map(_.line), Seq(5))
  }

  dir.test("a Pkl evaluation error points at the first frame in the project's files, not in the schema") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    val error =
      s"""Failed to parse config file: –– Pkl Error ––
         |Duplicate module ids in project: a. Module ids must be unique.
         |
         |15 | throw("Duplicate module ids in project: \\(dups.join(", ")). Module ids must be unique.")
         |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
         |at ba.sake.deder.config.DederProject#modulesValidation.<function#1> (file:///elsewhere/DederProject.pkl)
         |
         |10 | modules {
         |     ^^^^^^^^^
         |at deder#modules (${file.toNIO.toUri})
         |""".stripMargin
    // a schema amended by a local path is one of the tracked config files, but outside the project
    val p = BuildProblems.configProblem(error, Seq(file, os.Path("/elsewhere/DederProject.pkl"))).get
    assertEquals((p.file, p.line, p.startColumn, p.endColumn), (file, 9, 0, "modules {".length))
    assertEquals(p.message, "Duplicate module ids in project: a. Module ids must be unique.")
    assertEquals(p.moduleIds, Seq.empty)
  }

  dir.test("a Pkl syntax error is left to the Pkl language server") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl.replace("modules {", "modules {{"))
    val error =
      s"""Failed to parse config file: –– Pkl Error ––
         |Unexpected token: `{`.
         |
         |10 | modules {{
         |              ^
         |at deder (${file.toNIO.toUri})
         |""".stripMargin
    assertEquals(BuildProblems.configProblem(error, Seq(file)), None)
  }

  dir.test("an error that isn't from Pkl goes on the first line") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    val p = BuildProblems.configProblem("Failed to parse config file: Cyclic moduleDeps: a -> b -> a", Seq(file)).get
    assertEquals((p.line, p.message), (0, "Failed to parse config file: Cyclic moduleDeps: a -> b -> a"))
  }

  dir.test("problems on the same spot from several modules are merged, and cleared on success") { d =>
    val file = d / "deder.pkl"
    os.write(file, pkl)
    var published = Seq.empty[Seq[BuildProblem]]
    val bp = new BuildProblems(() => Seq(file), ps => published = published ++ Seq(ps))
    val err = resolutionError("Error downloading com.example.nope:nope-lib_3:1.0\n  not found: x")
    bp.taskFinished("a", "dependencyJars", Some(new RuntimeException("wrapped", err)))
    bp.taskFinished("a-test", "dependencyJars", Some(err))
    bp.taskFinished("a-test", "dependencyJars", Some(err)) // unchanged: not published again
    bp.taskFinished("b", "compile", None) // nothing to clear: not published
    assertEquals(published.size, 2)
    assertEquals(published.last.map(_.moduleIds), Seq(Seq("a", "a-test")))
    bp.taskFinished("a", "dependencyJars", Some(new IllegalStateException("not a resolution error")))
    bp.taskFinished("a-test", "dependencyJars", None)
    assertEquals(published.last, Seq.empty)
  }
}
