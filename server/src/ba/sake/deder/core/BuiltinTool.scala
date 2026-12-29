package ba.sake.deder.core

import scala.collection.immutable.VectorMap
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

/** Tools that ship in the server JAR. `deder tool <name>` runs them on the server's own classpath and JVM, so they
  * always match the server version and need no download. A `tools` entry with the same name in `deder.pkl` replaces
  * the built-in one.
  */
enum BuiltinTool(val mainClass: String, val description: String) {
  case tui
      extends BuiltinTool(
        "ba.sake.deder.tuidashboard.app.TuiDashboardMain",
        "Terminal dashboard: live requests, history, stats, run tasks"
      )
  case webui
      extends BuiltinTool(
        "ba.sake.deder.webdashboard.WebDashboardMain",
        "Web dashboard on http://127.0.0.1:9292 (--port, --host to change)"
      )
}

object BuiltinTool {

  /** Built-in and configured tools by name, with their descriptions. Configured ones replace built-ins of the same
    * name.
    */
  def all(configured: java.util.Map[String, ? <: ba.sake.deder.config.DederProject.ServerTool]): VectorMap[String, String] = {
    val builtins = VectorMap.from(values.map(t => t.toString -> t.description))
    val fromConfig: Seq[(String, String)] =
      if configured == null then Seq.empty
      else configured.asScala.toSeq.map((name, tool) => name -> Option(tool.description).getOrElse(""))
    builtins ++ fromConfig
  }

  def find(name: String): Option[BuiltinTool] = values.find(_.toString == name)

  /** The server's own classpath: the server JAR, started from the project root. */
  def serverClasspath: Seq[os.Path] =
    System
      .getProperty("java.class.path")
      .split(java.io.File.pathSeparator)
      .toSeq
      .filter(_.nonEmpty)
      .map(p => os.Path(p, DederGlobals.projectRootDir))

  /** The `java` executable running the server: JDK 21+, which the built-in tools need. */
  def serverJava: String =
    ProcessHandle.current().info().command().toScala.getOrElse("java")
}
