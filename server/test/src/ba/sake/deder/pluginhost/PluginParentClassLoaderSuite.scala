package ba.sake.deder.pluginhost

import java.net.URLClassLoader

class PluginParentClassLoaderSuite extends munit.FunSuite {

  private val pluginLoader = URLClassLoader(Array.empty, PluginParentClassLoader.create())

  test("plugins share the plugin API and the libraries in its signatures with the server") {
    for name <- Seq(
        "ba.sake.deder.plugin.DederPlugin",
        "ba.sake.deder.config.DederProject",
        "scala.Option",
        "os.Path",
        "geny.Writable",
        "ba.sake.tupson.JsonRW",
        // in the signatures of codecs that plugins derive with `derives JsonRW`
        "com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter"
      )
    do assertEquals(pluginLoader.loadClass(name), getClass.getClassLoader.loadClass(name), name)
  }

  test("plugins get JDK classes") {
    assertEquals(pluginLoader.loadClass("java.sql.Connection"), classOf[java.sql.Connection])
  }

  test("server internals and the server's other libraries are hidden from plugins") {
    for name <- Seq(
        "ba.sake.deder.tasks.Task",
        "ba.sake.deder.pluginhost.PluginLoader",
        "ba.sake.deder.plugins.FakePluginConfig",
        "org.jgrapht.Graph",
        "com.typesafe.scalalogging.StrictLogging"
      )
    do intercept[ClassNotFoundException](pluginLoader.loadClass(name))
  }

  test("resources of hidden libraries are hidden too") {
    assert(getClass.getClassLoader.getResource("org/jgrapht/Graph.class") != null)
    assertEquals(pluginLoader.getResource("org/jgrapht/Graph.class"), null)
    assert(pluginLoader.getResource("os/Path.class") != null)
  }
}
