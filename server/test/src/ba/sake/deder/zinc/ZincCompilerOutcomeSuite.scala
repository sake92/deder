package ba.sake.deder.zinc

import javax.tools.ToolProvider
import ba.sake.deder.core.{CacheStatsRegistry, ProjectContext, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolver}

class ZincCompilerOutcomeSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(3, "min")

  private val scala3Version = "3.9.0"
  private val scala2Version = "2.13.16"

  private val registry = CacheStatsRegistry()
  private val resolver = new DependencyResolver(Seq.empty, registry)
  private val compilersCache = ZincCompilersCache(registry)

  private class CompiledModule(root: os.Path) {
    private val out = root / ".deder" / "out" / "mod" / "compile"
    val classesDir: os.Path = out / "classes"
    val zincCacheFile: os.Path = out / "zinc" / "inc_compile.zip"
    private val outcomeNotifications = Seq.newBuilder[ServerNotification]

    /** How the compilation ended, as reported to CLI and BSP clients. */
    def outcomes: Seq[ServerNotification] = outcomeNotifications.result()

    def source(name: String, content: String): Unit =
      os.write.over(root / "src" / name, content, createFolders = true)

    def compile(scalaVersion: String = scala3Version, javacOptions: Seq[String] = Seq.empty) = {
      val notifications = ServerNotificationsLogger {
        case n @ (_: ServerNotification.CompileFinished | _: ServerNotification.CompileFailed) =>
          outcomeNotifications += n
        case _ =>
      }
      val (compilerDep, libraryDep) =
        if scalaVersion.startsWith("3.") then ("org.scala-lang::scala3-compiler", "org.scala-lang::scala3-library")
        else ("org.scala-lang:scala-compiler", "org.scala-lang:scala-library")
      def fetch(dep: String) = resolver.fetchFiles(Seq(Dependency.make(s"$dep:$scalaVersion", scalaVersion)))
      os.makeDir.all(classesDir)
      ProjectContext.run(ProjectContext(root)) {
        compilersCache
          .get(scalaVersion, resolver)
          .compile(
            javaHome = None,
            scalaVersion = scalaVersion,
            compilerJars = fetch(compilerDep),
            compileClasspath = fetch(libraryDep),
            zincCacheFile = zincCacheFile,
            sources = os.list(root / "src"),
            classesDir = classesDir,
            scalacOptions = Seq.empty,
            javacOptions = javacOptions,
            zincLogger = DederZincLogger(notifications, "mod"),
            moduleId = "mod",
            notifications = notifications,
            ownOutputDirs = Seq(classesDir)
          )
      }
    }
  }

  private def withModule(testCode: (CompiledModule, os.Path) => Unit): Unit = {
    val root = os.temp.dir(prefix = "deder-zinc-outcome")
    try testCode(CompiledModule(root), root)
    finally os.remove.all(root)
  }

  /** Javac options that run an annotation processor with the given `process` body. */
  private def crashingProcessor(root: os.Path, body: String): Seq[String] = {
    val dir = root / "processor"
    os.write(
      dir / "Crashing.java",
      s"""import java.util.Set;
         |import javax.annotation.processing.*;
         |import javax.lang.model.SourceVersion;
         |import javax.lang.model.element.TypeElement;
         |import javax.tools.Diagnostic;
         |
         |@SupportedAnnotationTypes("*")
         |public class Crashing extends AbstractProcessor {
         |  @Override public SourceVersion getSupportedSourceVersion() { return SourceVersion.latest(); }
         |  @Override public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment env) {
         |    $body
         |  }
         |}
         |""".stripMargin,
      createFolders = true
    )
    val exitCode = ToolProvider.getSystemJavaCompiler
      .run(null, null, null, "-proc:none", "-d", dir.toString, (dir / "Crashing.java").toString)
    assertEquals(exitCode, 0)
    Seq("-processorpath", dir.toString, "-processor", "Crashing")
  }

  private val warn = """processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "careful");"""

  test("Java problems are reported with the real source file") {
    import ba.sake.deder.core.CompileSeverity
    withModule { (module, root) =>
      val file = root / "src" / "A.java"

      module.source("A.java", "public class A { Nope a; }")
      val failed = module.compile()
      assertEquals(failed.problems.map(_.position.sourceFile.get), Seq(file.toIO))
      val diagnostics = failed.diagnostics.flatMap(f => f.diagnostics.map(d => (f.file.path.toString, d.severity)))
      assertEquals(diagnostics, List("src/A.java" -> CompileSeverity.Error))

      module.source("A.java", "public class A { java.util.List<String> a = new java.util.ArrayList(); }")
      val warned = module.compile(javacOptions = Seq("-Xlint:unchecked"))
      assertEquals(warned.errors, 0)
      assertEquals(warned.problems.map(_.position.sourceFile.get), Seq(file.toIO))
    }
  }

  test("a compiler crash after a warning is not a successful compile") {
    withModule { (module, root) =>
      module.source("A.java", "public class A {}")
      val options = crashingProcessor(root, s"""$warn throw new IllegalStateException("boom");""")
      intercept[Exception](module.compile(javacOptions = options))
      assertEquals(module.outcomes, Seq(ServerNotification.CompileFailed("mod", 0, 1)))
    }
  }

  test("a linkage error in the compiler fails the compile with an exception the task executor handles") {
    withModule { (module, root) =>
      module.source("A.java", "public class A {}")
      val options = crashingProcessor(root, s"""$warn throw new NoSuchMethodError("boom");""")
      intercept[Exception](module.compile(javacOptions = options))
      assertEquals(module.outcomes, Seq(ServerNotification.CompileFailed("mod", 0, 1)))
    }
  }

  test("javac crashing in a module where scalac succeeds is not a successful compile") {
    withModule { (module, root) =>
      module.source("A.java", "public class A {}")
      module.source("B.scala", "class B")
      val options = crashingProcessor(root, """throw new IllegalStateException("boom");""")
      intercept[Exception](module.compile(javacOptions = options))
      assertEquals(module.outcomes, Seq(ServerNotification.CompileFailed("mod", 0, 0)))
    }
  }

  test("the outcome is reported once, with error and warning counts") {
    withModule { (module, _) =>
      module.source("A.scala", "class A { @deprecated(\"old\", \"1\") def a = 1 }")
      assertEquals(module.compile().errors, 0)
      module.source("A.scala", "class A { val x: Int = \"\" }")
      assertEquals(module.compile().errors, 1)
      assertEquals(
        module.outcomes,
        Seq(ServerNotification.CompileFinished("mod", 0, 0), ServerNotification.CompileFailed("mod", 1, 0))
      )
    }
  }

  // Zinc records only new class files as javac's outputs, so it would never delete one that was already there
  test("a failed compile leaves no class files that Zinc does not know about") {
    withModule { (module, root) =>
      module.source("A.java", "package p; public class A {}")
      module.source("B.scala", "package p; class B { val x: Int = \"\" }")
      assertEquals(module.compile().errors, 1)
      module.source("B.scala", "package p; class B")
      assertEquals(module.compile().errors, 0)
      assertEquals(os.list(module.classesDir / "p").map(_.last).filter(_.endsWith(".class")), Seq("A.class", "B.class"))

      os.remove(root / "src" / "A.java")
      assertEquals(module.compile().errors, 0)
      assert(!os.exists(module.classesDir / "p" / "A.class"), "A.class is stale")
    }
  }

  private def checkNoLeftoverAfter(damage: CompiledModule => Unit): Unit =
    withModule { (module, root) =>
      module.source("A.java", "package p; public class A {}")
      module.source("B.java", "package p; public class B {}")
      assertEquals(module.compile().errors, 0)
      damage(module)
      assertEquals(module.compile().errors, 0)
      assertEquals(os.list(module.classesDir / "p").map(_.last), Seq("A.class", "B.class"))

      os.remove(root / "src" / "A.java")
      assertEquals(module.compile().errors, 0)
      assertEquals(os.list(module.classesDir / "p").map(_.last), Seq("B.class"))
      assertEquals(os.list(module.zincCacheFile / os.up), Seq(module.zincCacheFile))
    }

  test("a class is deleted with its source after Zinc's analysis was lost") {
    checkNoLeftoverAfter(module => os.remove(module.zincCacheFile))
  }

  test("a class is deleted with its source after Zinc's analysis was damaged") {
    checkNoLeftoverAfter(module => os.write.over(module.zincCacheFile, "xx"))
  }

  test("classes written by a killed compile are deleted") {
    checkNoLeftoverAfter { module =>
      // the state after the server is killed: a new class that the analysis doesn't have
      os.write(module.classesDir / "p" / "New.class", "")
      os.write(module.zincCacheFile / os.up / s"${module.zincCacheFile.last}.running", "")
    }
  }

  test("switching from Scala 3 to Scala 2 deletes the old TASTy files") {
    withModule { (module, _) =>
      module.source("A.scala", "package p\nclass A { def x: Int = 1 }")
      module.compile(scala3Version)
      assert(os.exists(module.classesDir / "p" / "A.tasty"))

      assertEquals(module.compile(scala2Version).errors, 0)
      assertEquals(os.list(module.classesDir / "p").map(_.last), Seq("A.class"))
    }
  }
}
