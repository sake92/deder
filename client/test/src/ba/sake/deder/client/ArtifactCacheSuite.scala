package ba.sake.deder.client

import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.HexFormat
import com.sun.net.httpserver.HttpServer
import munit.FunSuite
import ba.sake.deder.client.ArtifactCache.ArtifactType

class ArtifactCacheSuite extends FunSuite {

  private val EarlyAccess = "early-access"

  test("a new early-access release replaces both the server and the test-runner") {
    withRelease { (release, cache, _) =>
      release.publish("build1", "2026-12-24T10:00:00Z")
      assertEquals(resolve(cache), ("server build1", "test-runner build1"))

      release.publish("build2", "2026-12-29T10:00:00Z")
      assertEquals(resolve(cache), ("server build2", "test-runner build2"))
    }
  }

  test("an unchanged early-access release is not downloaded again") {
    withRelease { (release, cache, _) =>
      release.publish("build1", "2026-12-24T10:00:00Z")
      resolve(cache)
      assertEquals(release.jarDownloads, 2)

      assertEquals(resolve(cache), ("server build1", "test-runner build1"))
      assertEquals(release.jarDownloads, 2)
    }
  }

  test("a cache of an older client, with shared timestamps, gets the right test-runner") {
    withRelease { (release, cache, cacheDir) =>
      release.publish("build1", "2026-12-24T10:00:00Z")
      resolve(cache)
      // an older client downloaded only the new server, then marked the whole release as current
      release.publish("build2", "2026-12-29T10:00:00Z")
      os.write.over(releaseInfo(cacheDir), "updated_at=2026-12-29T10:00:00Z\nlast_check=2026-12-29T10:00:00Z\n")

      assertEquals(resolve(cache), ("server build2", "test-runner build2"))
    }
  }

  /** Same order as the client: server first. Every call is after the cooldown of the release checks. */
  private def resolve(cache: TestCache): (String, String) = {
    cache.expireCooldown()
    val server = os.read(os.Path(cache.cache.getArtifact(EarlyAccess, ArtifactType.SERVER)))
    val testRunner = os.read(os.Path(cache.cache.getArtifact(EarlyAccess, ArtifactType.TEST_RUNNER)))
    (server, testRunner)
  }

  private def releaseInfo(cacheDir: os.Path): os.Path = cacheDir / EarlyAccess / ".release-info"

  private class TestCache(val cache: ArtifactCache, cacheDir: os.Path) {
    def expireCooldown(): Unit = {
      val file = releaseInfo(cacheDir)
      if os.exists(file) then
        os.write.over(file, os.read(file).replaceAll("last_check=.*", "last_check=2020-01-01T00:00:00Z"))
    }
  }

  /** Stands in for GitHub: the API and the downloads of one release. */
  private class Release(server: HttpServer) {
    @volatile private var files = Map.empty[String, String]
    @volatile var jarDownloads = 0

    server.createContext(
      "/",
      exchange => {
        val name = exchange.getRequestURI.getPath.split('/').last
        if name.endsWith(".jar") then jarDownloads += 1
        files.get(name) match {
          case Some(content) =>
            val bytes = content.getBytes("UTF-8")
            exchange.sendResponseHeaders(200, bytes.length)
            exchange.getResponseBody.write(bytes)
          case None => exchange.sendResponseHeaders(404, -1)
        }
        exchange.close()
      }
    )

    def publish(build: String, updatedAt: String): Unit = {
      val jars = Map("deder-server.jar" -> s"server $build", "deder-test-runner.jar" -> s"test-runner $build")
      val checksums = jars.map((name, content) => s"${sha256(content)}  $name").mkString("\n")
      files = jars ++ Map(
        "checksums_sha256.txt" -> checksums,
        EarlyAccess -> s"""{"updated_at": "$updatedAt"}"""
      )
    }

    private def sha256(content: String): String =
      HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes("UTF-8")))
  }

  private def withRelease(test: (Release, TestCache, os.Path) => Unit): Unit = {
    val cacheDir = os.temp.dir(prefix = "deder-artifact-cache")
    val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    try {
      val release = Release(server)
      server.start()
      val url = s"http://127.0.0.1:${server.getAddress.getPort}"
      val cache = ArtifactCache(_ => (), cacheDir.toNIO, s"$url/api/", s"$url/download")
      test(release, TestCache(cache, cacheDir), cacheDir)
    } finally {
      server.stop(0)
      os.remove.all(cacheDir)
    }
  }
}
