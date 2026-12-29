package ba.sake.deder.cli

import scala.jdk.CollectionConverters.*
import ba.sake.deder.project.*
import ba.sake.deder.core.*

/** Server-side part of `deder doctor`. The client checks java/server.properties/sockets/.bsp before connecting. */
object DoctorChecks {

  enum Status:
    case OK, INFO, WARN, FAIL

  case class Check(status: Status, name: String, message: String, hint: Option[String] = None)

  def run(projectState: DederProjectState, clientVersion: String): Seq[Check] =
    Seq(serverCheck(), versionCheck(clientVersion)) ++ projectChecks(projectState)

  private def serverCheck(): Check = {
    val runtime = s"Java ${Runtime.version()} (${sys.props.getOrElse("java.vendor", "unknown vendor")})"
    Check(Status.OK, "Server", s"${serverVersion.getOrElse("unknown version")}, PID ${ProcessHandle.current().pid()}, $runtime")
  }

  private def serverVersion: Option[String] = Option(DederGlobals.version).filter(_.nonEmpty)

  private def versionCheck(clientVersion: String): Check = {
    def normalize(v: String) = v.strip.stripPrefix("v")
    val client = Option(clientVersion).map(normalize).filter(v => v.nonEmpty && v != "unknown")
    (client, serverVersion.map(normalize)) match {
      case (Some(c), Some(s)) if c == s => Check(Status.OK, "Versions", s"client and server are both $s")
      case (Some(c), Some(s)) =>
        Check(
          Status.WARN,
          "Versions",
          s"client $c, server $s",
          Some("Usually fine, but if something misbehaves update the client or the Deder version in PklProject")
        )
      case _ => Check(Status.INFO, "Versions", s"client ${clientVersion}, server ${serverVersion.getOrElse("unknown")}")
    }
  }

  private def projectChecks(projectState: DederProjectState): Seq[Check] =
    projectState.readState(useLastGood = false) match {
      case Left(error) =>
        Seq(
          Check(
            Status.FAIL,
            "deder.pkl",
            indentContinuationLines(error),
            Some("Fix the config, the server reloads it automatically on save")
          )
        )
      case Right(state) =>
        val modulesCount = state.projectConfig.modules.size
        Seq(Check(Status.OK, "deder.pkl", s"evaluated successfully, $modulesCount module(s)")) ++
          pluginChecks(projectState, state.projectConfig.plugins.asScala.map(_.id).toSeq) ++
          bspChecks(state.projectConfig.bspEnabled)
    }

  private def pluginChecks(projectState: DederProjectState, configuredIds: Seq[String]): Seq[Check] =
    if configuredIds.isEmpty then Seq(Check(Status.OK, "Plugins", "none configured"))
    else {
      val loadedMap = projectState.internals.loadedPlugins.map(p => p.id -> p).toMap
      configuredIds.map { id =>
        loadedMap.get(id) match {
          case Some(plugin) if plugin.error.isEmpty =>
            Check(Status.OK, "Plugins", s"'$id' loaded (${plugin.taskNames.size} task(s))")
          case Some(plugin) =>
            Check(Status.FAIL, "Plugins", s"'$id' failed to load: ${indentContinuationLines(plugin.error.get)}")
          case None =>
            Check(Status.FAIL, "Plugins", s"'$id' not loaded", Some("Check .deder/logs/server.log"))
        }
      }
    }

  private def bspChecks(bspEnabled: Boolean): Seq[Check] = {
    val bspConfigExists = os.exists(DederGlobals.projectRootDir / ".bsp" / "deder-bsp.json")
    if bspEnabled then Seq(Check(Status.OK, "BSP", "enabled"))
    else if bspConfigExists then
      Seq(
        Check(
          Status.WARN,
          "BSP",
          "disabled in deder.pkl (bspEnabled = false, default when CI env var is set) but .bsp/deder-bsp.json exists",
          Some("Your IDE cannot connect; set bspEnabled = true and restart the server with `deder shutdown`")
        )
      )
    else Seq(Check(Status.INFO, "BSP", "disabled in deder.pkl"))
  }

  // keep multi-line errors (Pkl evaluation, stack traces) aligned under the check line
  private def indentContinuationLines(text: String): String =
    text.strip.linesIterator.mkString("\n       ")

  def render(checks: Seq[Check]): String =
    checks
      .map { c =>
        val status = c.status match {
          case Status.OK   => "[ OK ]"
          case Status.INFO => "[INFO]"
          case Status.WARN => "[WARN]"
          case Status.FAIL => "[FAIL]"
        }
        val hint = c.hint.fold("")(h => s"\n       -> $h")
        s"$status ${c.name}: ${c.message}$hint"
      }
      .mkString("\n")
}
