package ba.sake.deder.zinc

import java.util.concurrent.atomic.AtomicBoolean
import ba.sake.deder.{
  CacheStatsRegistry,
  DederGlobals,
  ProjectContext,
  RequestContext,
  ServerNotificationsLogger,
  TaskCancelledException
}
import ba.sake.deder.deps.{Dependency, DependencyResolver}

class ZincCompilerCancellationSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(3, "min")

  private val scalaVersion = "3.9.0"

  // The Scala 3 compiler bridge stops without an error when it is cancelled, so Zinc returns an analysis
  // that lists the sources as compiled but has none of their classes. Storing it made the next compile a
  // no-op that reported success with the classes missing.
  test("a cancelled compile does not store Zinc's analysis") {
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
      resolver.fetchFiles(Seq(Dependency.make(s"org.scala-lang::scala3-compiler:$scalaVersion", scalaVersion)))
    val libraryJars =
      resolver.fetchFiles(Seq(Dependency.make(s"org.scala-lang::scala3-library:$scalaVersion", scalaVersion)))
    val compilersCache = ZincCompilersCache(registry)
    val notifications = ServerNotificationsLogger(_ => ())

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
    } finally {
      DederGlobals.cancellationTokens.remove(requestContext.requestId)
      os.remove.all(root)
    }
  }
}
