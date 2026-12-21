package ba.sake.deder.pluginhost

import java.net.URLClassLoader
import java.util.concurrent.atomic.AtomicInteger
import ba.sake.deder.plugin.DederPlugin

class RetiredPluginsSuite extends munit.FunSuite {

  private class CountingPlugin extends DederPlugin {
    val closed = AtomicInteger(0)
    def id: String = "counting"
    override def close(): Unit = closed.incrementAndGet()
  }

  private def loaded(plugin: DederPlugin) =
    LoadedPlugin(plugin, Seq.empty, Seq.empty, URLClassLoader(Array.empty, getClass.getClassLoader))

  test("retired plugins are not closed while a request that may use them is running") {
    var inFlight = 1
    val retired = RetiredPlugins(() => inFlight)
    val plugin = CountingPlugin()
    retired.retire(Seq(loaded(plugin)))

    retired.closeIfIdle()
    assertEquals(plugin.closed.get, 0)

    inFlight = 0
    retired.closeIfIdle()
    assertEquals(plugin.closed.get, 1)
    retired.closeIfIdle()
    assertEquals(plugin.closed.get, 1, "closed only once")
  }

  test("closeAll closes retired plugins even while requests run, e.g. on shutdown") {
    val retired = RetiredPlugins(() => 3)
    val (a, b) = (CountingPlugin(), CountingPlugin())
    retired.retire(Seq(loaded(a), loaded(b)))
    retired.closeAll()
    assertEquals((a.closed.get, b.closed.get), (1, 1))
  }
}
