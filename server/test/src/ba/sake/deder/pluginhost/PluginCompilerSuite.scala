package ba.sake.deder.pluginhost

import ba.sake.deder.*
import ba.sake.deder.core.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.deps.{Dependency, DependencyResolver}
import ba.sake.deder.plugin as api
import ba.sake.deder.zinc.ZincCompilersCache

class PluginCompilerSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(3, "min")

  private val registry = CacheStatsRegistry()
  private val resolver = DependencyResolver(Seq.empty, registry)
  private val compiler = PluginCompiler(ZincCompilersCache(registry))
  private lazy val module = ConfigParser(writeJson = false)
    .parse(RepoRoot.path / "server/test/resources/sample-projects/multi/deder.pkl")
    .fold(error => fail(error), _.modules.get(0))

  private def scalaLibrary(scalaVersion: String): Seq[os.Path] = {
    val library = if scalaVersion.startsWith("3.") then "org.scala-lang::scala3-library" else "org.scala-lang:scala-library"
    resolver.fetchFiles(Seq(Dependency.make(s"$library:$scalaVersion", scalaVersion)))
  }

  private class Fixture(root: os.Path, scalaVersion: String) {
    val taskOut: os.Path = root / ".deder/out/mod/mytask"
    val classesDir: os.Path = taskOut / "classes"

    def source(name: String, content: String): os.Path = {
      val file = root / "src" / name
      os.write.over(file, content, createFolders = true)
      file
    }

    def request(sources: os.Path*): api.CompileRequest =
      api.CompileRequest(scalaVersion, sources, scalaLibrary(scalaVersion), classesDir)

    def compile(request: api.CompileRequest): api.CompileResult =
      ProjectContext.run(ProjectContext(root)) { compiler.compile(request, module, taskOut, resolver) }
  }

  private def withFixture(scalaVersion: String)(testCode: Fixture => Unit): Unit = {
    val root = os.temp.dir(prefix = "deder-plugin-compiler")
    try testCode(Fixture(root, scalaVersion))
    finally os.remove.all(root)
  }

  for scalaVersion <- Seq("3.9.0", "2.13.16") do {

    test(s"compiles Scala and Java sources that use each other, Scala $scalaVersion") {
      withFixture(scalaVersion) { f =>
        val scalaFile = f.source("A.scala", "class A { def b = new B }")
        val javaFile = f.source("B.java", "public class B { A a; }")
        val result = f.compile(f.request(scalaFile, javaFile))
        assert(result.success, result.diagnostics)
        assertEquals(os.list(f.classesDir).map(_.last).filter(_.endsWith(".class")).toSet, Set("A.class", "B.class"))
      }
    }

    test(s"returns errors with their positions, and compiles again after a fix, Scala $scalaVersion") {
      withFixture(scalaVersion) { f =>
        val good = f.source("Good.scala", "class Good")
        val content = "class Bad {\n  val x: Int = \"text\"\n}\n"
        val bad = f.source("Bad.scala", content)

        val failed = f.compile(f.request(good, bad))
        assert(!failed.success)
        assertEquals(failed.errors.map(_.file), Seq(Some(bad)))
        val error = failed.errors.head
        assertEquals((error.line, error.column, error.offset), (Some(2), Some(16), Some(content.indexOf("\"text\""))))
        assert(error.message.contains("Int"), error.message)
        assert(!error.message.contains("\u001b"), error.message)

        f.source("Bad.scala", "class Bad { val x: Int = 1 }")
        assert(f.compile(f.request(good, bad)).success)
        assert(os.exists(f.classesDir / "Good.class"))
        assert(os.exists(f.classesDir / "Bad.class"))
      }
    }
  }

  test("returns the real path of Java sources with errors") {
    withFixture("3.9.0") { f =>
      val source = f.source("B.java", "public class B {\n  Nope a;\n}")
      val error = f.compile(f.request(source)).errors.head
      assertEquals((error.file, error.line, error.column), (Some(source), Some(2), Some(3)))
    }
  }

  test("every call reports all warnings and starts with an empty classes directory") {
    withFixture("3.9.0") { f =>
      val old = f.source("Old.scala", "class Old")
      val warns = f.source("Warns.scala", "object Old2 { @deprecated(\"x\", \"1\") def a = 1 }\nobject Warns { Old2.a }")
      def compile(sources: os.Path*) = f.compile(f.request(sources*).withScalacOptions(Seq("-deprecation")))

      val first = compile(old, warns)
      assert(first.success, first.diagnostics)
      assert(first.warnings.nonEmpty)
      assertEquals(compile(old, warns).warnings, first.warnings)
      assertEquals(compile(warns).warnings, first.warnings)
      assert(!os.exists(f.classesDir / "Old.class"))
    }
  }

  test("refuses a classes directory outside the task's output directory, and leaves it alone") {
    withFixture("3.9.0") { f =>
      val source = f.source("A.scala", "class A")
      val library = scalaLibrary("3.9.0")
      for dir <- Seq(source / os.up, f.taskOut) do {
        val request = api.CompileRequest("3.9.0", Seq(source), library, dir)
        val error = intercept[IllegalArgumentException](f.compile(request))
        assert(error.getMessage.contains("classesDir must be"), error.getMessage)
      }
      assert(os.exists(source))
    }
  }
}
