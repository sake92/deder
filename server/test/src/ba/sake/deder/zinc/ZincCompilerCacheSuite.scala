package ba.sake.deder.zinc

import java.util.concurrent.{CountDownLatch, Executors, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.Using
import ba.sake.deder.{CacheStatsRegistry, ProjectContext, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolver}

class ZincCompilerCacheSuite extends munit.FunSuite {

  override val munitTimeout = scala.concurrent.duration.Duration(3, "min")

  test("concurrent bridge lookups can proceed before either caller creates the cached compiler") {
    val lookupsStarted = new CountDownLatch(2)
    val releaseLookups = new CountDownLatch(1)
    val lookupCount = new AtomicInteger()
    val registry = CacheStatsRegistry()
    val resolver = new DependencyResolver(Seq.empty, registry) {
      override def fetchFile(dependency: Dependency): os.Path = {
        lookupCount.incrementAndGet()
        lookupsStarted.countDown()
        if !releaseLookups.await(15, TimeUnit.SECONDS) then
          throw new TimeoutException("bridge lookups should be released by the test")
        os.pwd / "compiler-bridge.jar"
      }
    }
    val cache = ZincCompilersCache(registry)
    val scalaVersion = "3.7.4"

    Using.resource(Executors.newVirtualThreadPerTaskExecutor()) { executor =>
      val first = executor.submit[ZincCompiler](() => cache.get(scalaVersion, resolver))
      val second = executor.submit[ZincCompiler](() => cache.get(scalaVersion, resolver))

      try assert(lookupsStarted.await(5, TimeUnit.SECONDS), "neither lookup should hold the compiler cache lock")
      finally releaseLookups.countDown()

      val compiler = first.get(5, TimeUnit.SECONDS)
      val otherCompiler = second.get(5, TimeUnit.SECONDS)
      assert(compiler eq otherCompiler)
      assert(cache.get(scalaVersion, resolver) eq compiler)
      assertEquals(lookupCount.get(), 2)
    }
  }

  test("close() clears setup cache") {
    val tmpDir = os.temp.dir()
    val dummyJar = tmpDir / "dummy.jar"
    val jos = new java.util.jar.JarOutputStream(new java.io.FileOutputStream(dummyJar.toIO))
    jos.close()

    val compiler = ZincCompiler(dummyJar, CacheStatsRegistry(), "3.7.0")

    // Access private caches via reflection
    val setupField = compiler.getClass.getDeclaredField("setupCache")
    setupField.setAccessible(true)
    val setupCache = setupField.get(compiler).asInstanceOf[com.github.blemale.scaffeine.Cache[?, ?]]

    // Starts empty
    assertEquals(setupCache.estimatedSize(), 0L)

    // close() on empty should not throw
    compiler.close()
    assertEquals(setupCache.estimatedSize(), 0L)

    os.remove.all(tmpDir)
  }

  // The caches expire what wasn't accessed for some minutes, a slow compile can take longer. Closing its class loaders
  // made the compiler crash with NoClassDefFoundError.
  for (scalaVersion, compilerDep, libraryDep) <- Seq(
      ("3.9.0", "org.scala-lang::scala3-compiler", "org.scala-lang::scala3-library"),
      ("2.13.16", "org.scala-lang:scala-compiler", "org.scala-lang:scala-library")
    )
  do
    test(s"a Scala $scalaVersion compile finishes when its compiler is evicted from the cache") {
      val root = os.temp.dir(prefix = "deder-zinc-evicted")
      val registry = CacheStatsRegistry()
      val resolver = new DependencyResolver(Seq.empty, registry)
      def fetch(dep: String) = resolver.fetchFiles(Seq(Dependency.make(s"$dep:$scalaVersion", scalaVersion)))
      val compiler = ZincCompilersCache(registry).get(scalaVersion, resolver)
      val evictions = new AtomicInteger()
      val notifications = ServerNotificationsLogger {
        case _: ServerNotification.CompileStarted =>
          compiler.close()
          Thread.sleep(500) // removal listeners run on another thread
          evictions.incrementAndGet()
        case _ =>
      }
      val classesDir = root / ".deder" / "out" / "mod" / "compile" / "classes"
      os.makeDir.all(classesDir)
      try
        // the second one needs a new compiler, the first one is closed
        for name <- Seq("A", "B") do {
          os.write(root / "src" / s"$name.scala", s"class $name { def x = List(1).map(_ + 1) }", createFolders = true)
          val result = ProjectContext.run(ProjectContext(root)) {
            compiler.compile(
              javaHome = None,
              scalaVersion = scalaVersion,
              compilerJars = fetch(compilerDep),
              compileClasspath = fetch(libraryDep),
              zincCacheFile = classesDir / os.up / "zinc" / "inc_compile.zip",
              sources = os.list(root / "src"),
              classesDir = classesDir,
              scalacOptions = Seq.empty,
              javacOptions = Seq.empty,
              zincLogger = DederZincLogger(notifications, "mod"),
              moduleId = "mod",
              notifications = notifications
            )
          }
          assertEquals(result.errors, 0)
          assert(os.exists(classesDir / s"$name.class"))
        }
      finally os.remove.all(root)
      assertEquals(evictions.get(), 2)
    }

  test("an evicted value is closed once, by its last user") {
    val closed = new AtomicInteger()
    val shared = ClosedWhenUnused("value", _ => closed.incrementAndGet())
    shared.use { _ =>
      intercept[IllegalStateException] {
        shared.use { _ =>
          shared.evict()
          throw IllegalStateException("a failed or cancelled compile")
        }
      }
      assertEquals(closed.get(), 0, "it is still in use")
    }
    assertEquals(closed.get(), 1)
    shared.evict()
    assertEquals(closed.get(), 1)
    assertEquals(shared.use(identity), None)
  }

  test("an evicted value that nobody uses is closed immediately") {
    val closed = new AtomicInteger()
    val shared = ClosedWhenUnused("value", _ => closed.incrementAndGet())
    assertEquals(shared.use(identity), Some("value"))
    assertEquals(closed.get(), 0)
    shared.evict()
    assertEquals(closed.get(), 1)
  }
}
