package ba.sake.deder.config

import munit.FunSuite
import ba.sake.deder.plugin.internal.DederCacheDir

// the same cases as the client's ArtifactCache.cacheDir: the server's Pkl cache must be in the client's cache dir
class DederCacheDirSuite extends FunSuite {

  private val home = if scala.util.Properties.isWin then "C:\\Users\\me" else "/home/me"

  test("DEDER_CACHE wins") {
    val dir = if scala.util.Properties.isWin then "D:\\ci\\deder" else "/ci/deder"
    assertEquals(DederCacheDir(Map("DEDER_CACHE" -> dir), "Linux", home), os.Path(dir))
  }

  test("Linux: XDG_CACHE_HOME, ignored when relative, else ~/.cache") {
    if !scala.util.Properties.isWin then {
      assertEquals(DederCacheDir(Map("XDG_CACHE_HOME" -> "/x/cache"), "Linux", home), os.Path("/x/cache/deder"))
      assertEquals(DederCacheDir(Map("XDG_CACHE_HOME" -> "rel"), "Linux", home), os.Path("/home/me/.cache/deder"))
      assertEquals(DederCacheDir(Map.empty, "Linux", home), os.Path("/home/me/.cache/deder"))
    }
  }

  test("macOS: ~/Library/Caches/Deder") {
    assertEquals(DederCacheDir(Map.empty, "Mac OS X", home), os.Path(home) / "Library" / "Caches" / "Deder")
  }

  test("Windows: LOCALAPPDATA, else ~/AppData/Local") {
    val local = if scala.util.Properties.isWin then "C:\\Users\\me\\AppData\\Local" else "/local"
    assertEquals(DederCacheDir(Map("LOCALAPPDATA" -> local), "Windows 11", home), os.Path(local) / "Deder" / "cache")
    assertEquals(DederCacheDir(Map.empty, "Windows 11", home), os.Path(home) / "AppData" / "Local" / "Deder" / "cache")
  }
}
