package ba.sake.deder.pluginhost

import ba.sake.deder.plugin.Hashable as ApiHashable
import ba.sake.deder.Hashable as ServerHashable

class PluginHashableSuite extends munit.FunSuite {

  private def writeTree(root: os.Path): os.Path = {
    os.write(root / "a.txt", "hello", createFolders = true)
    os.write(root / "sub" / "b.txt", "world", createFolders = true)
    root
  }

  test("plugin path hash depends on contents, not on where the directory is") {
    val tmp = os.temp.dir()
    val first = writeTree(tmp / "first")
    val second = writeTree(tmp / "second")
    val hashable = ApiHashable[os.Path]
    assertEquals(hashable.hash(first), hashable.hash(second))

    os.write.over(second / "sub" / "b.txt", "changed")
    assertNotEquals(hashable.hash(first), hashable.hash(second))
  }

  test("plugin and server hash paths the same way") {
    val dir = writeTree(os.temp.dir())
    assertEquals(ApiHashable[os.Path].hash(dir), ServerHashable[os.Path].hashStr(dir))
    assertEquals(ApiHashable[os.Path].hash(dir / "a.txt"), ServerHashable[os.Path].hashStr(dir / "a.txt"))
  }

  test("missing paths hash to empty string") {
    assertEquals(ApiHashable[os.Path].hash(os.temp.dir() / "missing"), "")
  }
}
