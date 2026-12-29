package ba.sake.deder.zinc

import java.util.concurrent.atomic.AtomicBoolean
import ba.sake.deder.core.{
  CacheStatsRegistry,
  DederGlobals,
  ProjectContext,
  RequestContext,
  ServerNotification,
  ServerNotificationsLogger,
  TaskCancelledException
}
import ba.sake.deder.deps.{Dependency, DependencyResolver}

class ZincCompilerCancellationSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(3, "min")

  // The Scala 3 compiler bridge stops without an error when it is cancelled, so Zinc returns an analysis
  // that lists the sources as compiled but has none of their classes. Storing it made the next compile a
  // no-op that reported success with the classes missing.
  test("a cancelled Scala 3 compile does not store Zinc's analysis") {
    checkCancelled("3.9.0", "org.scala-lang::scala3-compiler", "org.scala-lang::scala3-library")
  }

  // The Scala 2 compiler bridge throws instead, which must not be reported as a failed compile.
  test("a cancelled Scala 2 compile is reported as cancelled") {
    checkCancelled("2.13.16", "org.scala-lang:scala-compiler", "org.scala-lang:scala-library")
  }

  private def checkCancelled(scalaVersion: String, compilerDep: String, libraryDep: String): Unit = {
    val root = os.temp.dir(prefix = "deder-zinc-cancel")
    val sources = (1 to 3).map { i =>
      val file = root / "src" / s"A$i.scala"
      os.write(file, s"package p\nclass A$i { def x: Int = $i }\n", createFolders = true)
      file
    }
    val out = root / ".deder" / "out" / "mod" / "compile"
    val zincCacheFile = out / "zinc" / "inc_compile.zip"
    val classesDir = out / "classes"
    os.makeDir.all(classesDir)

    val registry = CacheStatsRegistry()
    val resolver = new DependencyResolver(Seq.empty, registry)
    val compilerJars =
      resolver.fetchFiles(Seq(Dependency.make(s"$compilerDep:$scalaVersion", scalaVersion)))
    val libraryJars =
      resolver.fetchFiles(Seq(Dependency.make(s"$libraryDep:$scalaVersion", scalaVersion)))
    val compilersCache = ZincCompilersCache(registry)
    val outcomes = Seq.newBuilder[ServerNotification]
    val notifications = ServerNotificationsLogger {
      case n @ (_: ServerNotification.CompileFinished | _: ServerNotification.CompileFailed) => outcomes += n
      case _                                                                                 =>
    }

    val requestContext = RequestContext()
    // cancelled before it starts: the bridge stops at its first progress callback
    DederGlobals.cancellationTokens.put(requestContext.requestId, new AtomicBoolean(true))
    try {
      ProjectContext.run(ProjectContext(root)) {
        RequestContext.current.supervisedWhere(requestContext) {
          intercept[TaskCancelledException] {
            compilersCache
              .get(scalaVersion, resolver)
              .compile(
                javaHome = None,
                scalaVersion = scalaVersion,
                compilerJars = compilerJars,
                compileClasspath = libraryJars,
                zincCacheFile = zincCacheFile,
                sources = sources,
                classesDir = classesDir,
                scalacOptions = Seq.empty,
                javacOptions = Seq.empty,
                zincLogger = DederZincLogger(notifications, "mod"),
                moduleId = "mod",
                notifications = notifications
              )
          }
        }
      }
      assert(!os.exists(zincCacheFile), "a cancelled compile must leave no analysis behind")
      assertEquals(outcomes.result(), Seq.empty)
    } finally {
      DederGlobals.cancellationTokens.remove(requestContext.requestId)
      os.remove.all(root)
    }
  }

  test("in-process javac stops when cancelled") {
    checkJavacCancelled(javaHome = None)
  }

  test("javac of another JDK, a separate process, is killed when cancelled") {
    checkJavacCancelled(javaHome = Some(java.nio.file.Path.of(sys.props("java.home"))))
  }

  /** Cancels as soon as javac writes the first class file. */
  private def checkJavacCancelled(javaHome: Option[java.nio.file.Path]): Unit = {
    val scalaVersion = "3.9.0"
    val root = os.temp.dir(prefix = "deder-javac-cancel")
    val methods = (1 to 30).map(i => s"int m$i(int x) { return x + $i; }").mkString("\n")
    val sources = (1 to 2000).map { i =>
      val file = root / "src" / s"A$i.java"
      os.write(file, s"class A$i { $methods }", createFolders = true)
      file
    }
    val classesDir = root / ".deder" / "out" / "mod" / "compile" / "classes"
    os.makeDir.all(classesDir)
    val registry = CacheStatsRegistry()
    val resolver = new DependencyResolver(Seq.empty, registry)
    def fetch(dep: String) = resolver.fetchFiles(Seq(Dependency.make(s"$dep:$scalaVersion", scalaVersion)))
    val notifications = ServerNotificationsLogger(_ => ())
    val compiler = ZincCompilersCache(registry).get(scalaVersion, resolver)
    val (compilerJars, libraryJars) = (fetch("org.scala-lang::scala3-compiler"), fetch("org.scala-lang::scala3-library"))

    val requestContext = RequestContext()
    val token = new AtomicBoolean(false)
    DederGlobals.cancellationTokens.put(requestContext.requestId, token)
    val canceller = Thread.ofVirtual().start { () =>
      while os.list(classesDir).isEmpty do Thread.sleep(5)
      token.set(true)
    }
    try {
      ProjectContext.run(ProjectContext(root)) {
        RequestContext.current.supervisedWhere(requestContext) {
          intercept[TaskCancelledException] {
            compiler.compile(
              javaHome = javaHome,
              scalaVersion = scalaVersion,
              compilerJars = compilerJars,
              compileClasspath = libraryJars,
              zincCacheFile = classesDir / os.up / "zinc" / "inc_compile.zip",
              sources = sources,
              classesDir = classesDir,
              scalacOptions = Seq.empty,
              javacOptions = Seq.empty,
              zincLogger = DederZincLogger(notifications, "mod"),
              moduleId = "mod",
              notifications = notifications
            )
          }
        }
      }
      assertEquals(os.list(classesDir), Seq.empty)
      Thread.sleep(500)
      assertEquals(os.list(classesDir), Seq.empty, "javac is still writing classes")
    } finally {
      canceller.interrupt()
      DederGlobals.cancellationTokens.remove(requestContext.requestId)
      os.remove.all(root)
    }
  }
}
