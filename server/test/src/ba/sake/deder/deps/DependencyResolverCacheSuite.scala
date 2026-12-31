package ba.sake.deder.deps

import java.time.Duration
import java.util.concurrent.{CountDownLatch, ExecutionException, FutureTask, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.AtomicInteger
import ba.sake.deder.core.{CacheStatsRegistry, ServerNotificationsLogger}
import coursierapi.{Artifact, Dependency as CoursierDependency, FetchResult, MavenRepository, Repository}
import coursierapi.error.ResolutionError

class DependencyResolverCacheSuite extends munit.FunSuite {

  test("depsCacheKey is stable for same deps in different order") {
    val dep1 = coursierapi.Dependency.of("org.scala-lang", "scala-library", "2.13.12")
    val dep2 = coursierapi.Dependency.of("com.lihaoyi", "os-lib_2.13", "0.9.1")

    val key1 = DependencyResolver.depsCacheKey(Seq(dep1, dep2))
    val key2 = DependencyResolver.depsCacheKey(Seq(dep2, dep1))

    assertEquals(key1, key2, "Cache key should be order-independent (sorted)")
  }

  test("fetchFiles returns empty for empty deps") {
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry())
    val result = resolver.fetchFiles(Seq.empty)
    assertEquals(result, Seq.empty)
  }

  test("interrupting a caller waiting for the same dependency leaves the active fetch running") {
    val fetchStarted = new CountDownLatch(1)
    val releaseFetch = new CountDownLatch(1)
    val fetchCount = new AtomicInteger()
    val jar = os.pwd / "test-dependency.jar"
    val artifact = Artifact.of(jar.toNIO.toUri.toString)
    val fetchResult = FetchResult.of(java.util.List.of(java.util.Map.entry(artifact, jar.toIO)))
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry()) {
      override def doFetch(
          dependencies: Seq[CoursierDependency],
          notifications: Option[ServerNotificationsLogger],
          boms: Seq[CoursierDependency],
          forcedVersions: Seq[CoursierDependency],
          replacedLibraries: Seq[String]
      ): FetchResult = {
        fetchCount.incrementAndGet()
        fetchStarted.countDown()
        if !releaseFetch.await(15, TimeUnit.SECONDS) then
          throw new TimeoutException("fetch should be released by the test")
        fetchResult
      }
    }
    val dependencies = Seq(Dependency.make("example:test-dependency:1.0", "3.9.0"))
    val activeFetch = new FutureTask[Seq[os.Path]](() => resolver.fetchFiles(dependencies))
    val waitingFetch = new FutureTask[Seq[os.Path]](() => resolver.fetchFiles(dependencies))
    val owner = Thread.ofVirtual().unstarted(activeFetch)
    val waiter = Thread.ofVirtual().unstarted(waitingFetch)

    try {
      owner.start()
      assert(fetchStarted.await(5, TimeUnit.SECONDS), "the first caller should start the fetch")

      waiter.start()
      waiter.interrupt()
      val failure = intercept[ExecutionException](waitingFetch.get(5, TimeUnit.SECONDS))
      assert(failure.getCause.isInstanceOf[InterruptedException])
      assert(!activeFetch.isDone, "the active fetch should continue")

      releaseFetch.countDown()
      assertEquals(activeFetch.get(5, TimeUnit.SECONDS), Seq(jar))
      assertEquals(resolver.fetchFiles(dependencies), Seq(jar))
      assertEquals(fetchCount.get(), 1)
    } finally {
      releaseFetch.countDown()
      val cleanupTimeout = Duration.ofSeconds(5)
      assert(owner.join(cleanupTimeout), "the active caller should exit")
      assert(waiter.join(cleanupTimeout), "the waiting caller should exit")
    }
  }

  test("buildDepTree detects requested version clashes even after resolution picks one winner") {
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry())
    val deps = Seq(
      Dependency.make("org.jsoup:jsoup:1.21.1", "3.7.4"),
      Dependency.make("org.jsoup:jsoup:1.16.2", "3.7.4"),
      Dependency.make("org.jsoup:jsoup:1.1.2", "3.7.4")
    )

    val tree = resolver.buildDepTree(deps)
    val jsoupConflict = tree.conflicts.find(_.coordinate == "org.jsoup:jsoup")

    assert(jsoupConflict.nonEmpty)
    assert(jsoupConflict.get.isConflict)
    assertEquals(jsoupConflict.get.requestedVersions.keySet, Set("1.21.1", "1.16.2", "1.1.2"))
    assertEquals(jsoupConflict.get.resolvedVersion, "1.21.1")
  }

  private def stubResult(): FetchResult = {
    val jar = os.pwd / "test-dependency.jar"
    FetchResult.of(java.util.List.of(java.util.Map.entry(Artifact.of(jar.toNIO.toUri.toString), jar.toIO)))
  }

  test("doFetch retries once when a concurrent cache update removed a file") {
    val attempts = new AtomicInteger()
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry()) {
      override protected def fetchOnce(
          dependencies: Seq[CoursierDependency],
          notifications: Option[ServerNotificationsLogger],
          boms: Seq[CoursierDependency],
          forcedVersions: Seq[CoursierDependency],
          replacedLibraries: Seq[String],
          repositories: Seq[Repository]
      ): FetchResult =
        if attempts.incrementAndGet() == 1 then
          throw new RuntimeException("wrapped", new java.nio.file.NoSuchFileException("/cache/x.pom"))
        else stubResult()
    }
    resolver.doFetch(Seq(CoursierDependency.of("example", "lib", "1.0-SNAPSHOT")))
    assertEquals(attempts.get(), 2)
  }

  /** Records if `~/.m2` was among the repositories of each fetch. */
  private class MavenLocalResolver(foundRemotely: Boolean)
      extends DependencyResolver(DependencyResolver.assembleRepositories(Seq.empty, true), CacheStatsRegistry()) {
    var usedMavenLocal = Seq.empty[Boolean]
    override protected def fetchOnce(
        dependencies: Seq[CoursierDependency],
        notifications: Option[ServerNotificationsLogger],
        boms: Seq[CoursierDependency],
        forcedVersions: Seq[CoursierDependency],
        replacedLibraries: Seq[String],
        repositories: Seq[Repository]
    ): FetchResult = {
      val hasMavenLocal = repositories.exists {
        case m: MavenRepository => m.getBase.endsWith(".m2/repository")
        case _                  => false
      }
      usedMavenLocal = usedMavenLocal ++ Seq(hasMavenLocal)
      if foundRemotely || hasMavenLocal then stubResult() else throw ResolutionError.of("not found")
    }
  }

  test("doFetch doesn't use ~/.m2 when the other repositories have everything") {
    val resolver = new MavenLocalResolver(foundRemotely = true)
    resolver.doFetch(Seq(CoursierDependency.of("example", "lib", "1.0")))
    assertEquals(resolver.usedMavenLocal, Seq(false))
  }

  test("doFetch uses ~/.m2 for what the other repositories don't have") {
    val resolver = new MavenLocalResolver(foundRemotely = false)
    resolver.doFetch(Seq(CoursierDependency.of("example", "lib", "1.0")))
    assertEquals(resolver.usedMavenLocal, Seq(false, true))
  }

  test("doFetch does not retry other failures") {
    val attempts = new AtomicInteger()
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry()) {
      override protected def fetchOnce(
          dependencies: Seq[CoursierDependency],
          notifications: Option[ServerNotificationsLogger],
          boms: Seq[CoursierDependency],
          forcedVersions: Seq[CoursierDependency],
          replacedLibraries: Seq[String],
          repositories: Seq[Repository]
      ): FetchResult = {
        attempts.incrementAndGet()
        throw new RuntimeException("not found")
      }
    }
    intercept[RuntimeException](resolver.doFetch(Seq(CoursierDependency.of("example", "lib", "1.0"))))
    assertEquals(attempts.get(), 1)
  }

  test("doFetch runs fetches with SNAPSHOT dependencies one at a time") {
    val running = new AtomicInteger()
    val maxRunning = new AtomicInteger()
    val resolver = new DependencyResolver(Seq.empty, CacheStatsRegistry()) {
      override protected def fetchOnce(
          dependencies: Seq[CoursierDependency],
          notifications: Option[ServerNotificationsLogger],
          boms: Seq[CoursierDependency],
          forcedVersions: Seq[CoursierDependency],
          replacedLibraries: Seq[String],
          repositories: Seq[Repository]
      ): FetchResult = {
        maxRunning.accumulateAndGet(running.incrementAndGet(), math.max)
        Thread.sleep(50)
        running.decrementAndGet()
        stubResult()
      }
    }
    // different dependency sets, so fetchFiles' per-key deduplication does not apply
    val threads = (1 to 4).map { i =>
      Thread.ofVirtual().start { () =>
        resolver.doFetch(
          Seq(CoursierDependency.of("example", "api", "1.0-SNAPSHOT"), CoursierDependency.of("example", s"m$i", "1.0"))
        )
      }
    }
    threads.foreach(t => assert(t.join(Duration.ofSeconds(10))))
    assertEquals(maxRunning.get(), 1)
  }

  test("isChanging recognizes SNAPSHOT and latest versions") {
    assert(DependencyResolver.isChanging(CoursierDependency.of("a", "b", "0.24.1-SNAPSHOT")))
    assert(DependencyResolver.isChanging(CoursierDependency.of("a", "b", "latest.release")))
    assert(!DependencyResolver.isChanging(CoursierDependency.of("a", "b", "0.24.1")))
  }
}
