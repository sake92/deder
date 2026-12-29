package ba.sake.deder

import scala.jdk.CollectionConverters.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.ServerTool

class BuiltinToolSuite extends munit.FunSuite {

  test("built-in tools' main classes ship with the server") {
    BuiltinTool.values.foreach { tool =>
      Class.forName(tool.mainClass, false, getClass.getClassLoader)
    }
  }

  test("configured tools come after built-ins and replace those of the same name") {
    val configured = Map(
      "webui" -> ServerTool(Seq("org:web:1").asJava, "my.Web", Seq.empty.asJava, "my web"),
      "fmt" -> ServerTool(Seq("org:fmt:1").asJava, "my.Fmt", Seq.empty.asJava, null)
    ).asJava
    val all = BuiltinTool.all(configured)
    assertEquals(all.keys.toSeq, Seq("tui", "webui", "fmt"))
    assertEquals(all("webui"), "my web")
    assertEquals(all("fmt"), "")
    assertEquals(all("tui"), BuiltinTool.tui.description)
  }

  test("without configured tools, only the built-ins") {
    assertEquals(BuiltinTool.all(null).keys.toSeq, Seq("tui", "webui"))
  }
}
