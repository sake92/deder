package ba.sake.deder.pluginhost

import java.nio.ByteBuffer
import ba.sake.deder.plugin.Hashable
import ba.sake.deder.plugin.internal.HashUtils
import ba.sake.tupson.{JsonRW, toJson}

class PluginHashableSuite extends munit.FunSuite {

  private def writeTree(root: os.Path): os.Path = {
    os.write(root / "a.txt", "hello", createFolders = true)
    os.write(root / "sub" / "b.txt", "world", createFolders = true)
    root
  }

  test("path hash depends on contents, not on where the directory is") {
    val tmp = os.temp.dir()
    val first = writeTree(tmp / "first")
    val second = writeTree(tmp / "second")
    assertEquals(Hashable[os.Path].hash(first), Hashable[os.Path].hash(second))

    os.write.over(second / "sub" / "b.txt", "changed")
    assertNotEquals(Hashable[os.Path].hash(first), Hashable[os.Path].hash(second))
  }

  test("missing paths hash to empty string") {
    assertEquals(Hashable[os.Path].hash(os.temp.dir() / "missing"), "")
  }

  // These encodings are part of every cache key (they are what the server used before Hashable moved to the plugin
  // API). If one of these assertions changes, every existing cache entry using that type is invalidated.
  test("encodings stay compatible with existing caches") {
    assertEquals(Hashable[String].hash("abc"), HashUtils.hashStr("abc"))
    assertEquals(Hashable[Int].hash(42), HashUtils.hashStr(ByteBuffer.allocate(4).putInt(42).array()))
    assertEquals(Hashable[Boolean].hash(true), HashUtils.hashStr(Array[Byte](1)))
    assertEquals(Hashable[Option[String]].hash(None), "")
    assertEquals(Hashable[Option[String]].hash(Some("a")), HashUtils.hashStr("a"))
    assertEquals(
      Hashable[Seq[String]].hash(Seq("a", "b")),
      HashUtils.hashStr(s"${HashUtils.hashStr("a")}-${HashUtils.hashStr("b")}")
    )
    val map = Map("x" -> "1", "y" -> "2")
    val expectedMap = map.toSeq
      .map((k, v) => (HashUtils.hashStr(k), HashUtils.hashStr(v)))
      .sortBy(_._1)
      .map((k, v) => s"$k=$v")
      .mkString("-")
    assertEquals(Hashable[Map[String, String]].hash(map), HashUtils.hashStr(expectedMap))
    assertEquals(Hashable[Long].hash(7L), HashUtils.hashStr(7L.toJson(spaces = 0, sort = true)))
    case class Pair(a: String, b: Int) derives JsonRW
    assertEquals(Hashable[Pair].hash(Pair("x", 1)), HashUtils.hashStr(Pair("x", 1).toJson(spaces = 0, sort = true)))
    // bigger than any buffer, with characters of 1 to 4 bytes
    val big = Pair("ač€😀\n".repeat(50_000), 1)
    assertEquals(Hashable[Pair].hash(big), HashUtils.hashStr(big.toJson(spaces = 0, sort = true)))
  }
}
