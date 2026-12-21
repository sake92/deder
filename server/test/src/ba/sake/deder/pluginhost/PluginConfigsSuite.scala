package ba.sake.deder.pluginhost

import java.util as ju
import org.pkl.config.java.mapper.Named

// Shaped like pkl-codegen-java output for the schema below: the plugin maps the entry to its module class.
final class MyModule(@Named("config") val config: MyConfig)
final class MyConfig(
    @Named("nullableList") val nullableList: ju.List[String],
    @Named("defaultList") val defaultList: ju.List[String],
    @Named("nullableObj") val nullableObj: Opt,
    @Named("defaultMap") val defaultMap: ju.Map[String, String],
    @Named("untouched") val untouched: String
)
final class Opt(@Named("x") val x: Long)

class PluginConfigsSuite extends munit.FunSuite {

  private val schema =
    """|module test.MyPlugin
       |
       |class MyPlugin {
       |  id: String
       |  version: String = "1.0"
       |  config: MyConfig = new {}
       |}
       |
       |class MyConfig {
       |  nullableList: Listing<String>? = null
       |  defaultList: Listing<String> = new { "d1" }
       |  nullableObj: Opt? = null
       |  defaultMap: Mapping<String, String> = new { ["a"] = "1" }
       |  untouched: String = "default"
       |}
       |
       |class Opt { x: Int = 1 }
       |""".stripMargin

  private def project(pluginsBody: String): os.Path = {
    val dir = os.temp.dir(prefix = "plugin-configs-")
    os.write(dir / "MyPlugin.pkl", schema)
    os.write(
      dir / "deder.pkl",
      s"""|import "MyPlugin.pkl" as P
          |
          |plugins: Listing<P.MyPlugin> = new {
          |$pluginsBody
          |}
          |""".stripMargin
    )
    dir / "deder.pkl"
  }

  test("plugin gets exactly the values deder.pkl evaluated to") {
    val pklFile = project(
      """|  new P.MyPlugin {
         |    id = "my-plugin"
         |    config {
         |      nullableList = new Listing { "a"; "b" }
         |      defaultList = new Listing { "x" }
         |      nullableObj = new P.Opt { x = 5 }
         |      defaultMap { ["b"] = "2" }
         |    }
         |  }
         |""".stripMargin
    )
    val config = PluginConfigs.map(PluginConfigs.read(pklFile)("my-plugin"), classOf[MyModule]).config
    assertEquals(config.nullableList, ju.List.of("a", "b"))
    assertEquals(config.defaultList, ju.List.of("x")) // replaced, not appended to the default "d1"
    assertEquals(config.nullableObj.x, 5L)
    assertEquals(config.defaultMap, ju.Map.of("a", "1", "b", "2"))
    assertEquals(config.untouched, "default")
  }

  test("entries are read by id") {
    val pklFile = project(
      """|  new P.MyPlugin { id = "first" }
         |  new P.MyPlugin { id = "second"; config { untouched = "changed" } }
         |""".stripMargin
    )
    val objects = PluginConfigs.read(pklFile)
    assertEquals(objects.keySet, Set("first", "second"))
    assertEquals(PluginConfigs.map(objects("first"), classOf[MyModule]).config.untouched, "default")
    assertEquals(PluginConfigs.map(objects("second"), classOf[MyModule]).config.untouched, "changed")
  }

  test("configText renders the config as Pkl") {
    val pklFile = project("""  new P.MyPlugin { id = "p"; config { untouched = "changed" } }""")
    val text = PluginConfigs.configText(PluginConfigs.read(pklFile)("p"))
    assert(text.startsWith("config = "), text)
    assert(text.contains("""untouched = "changed""""), text)
  }
}
