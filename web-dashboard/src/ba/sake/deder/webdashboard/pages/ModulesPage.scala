package ba.sake.deder.webdashboard.pages

import ba.sake.sharaf.*, ba.sake.sharaf.{given, *}
import scala.jdk.CollectionConverters.*
import ba.sake.deder.webdashboard.dtp.{ModuleInfo, ProjectView}

object ModulesPage {
  def modulesTable(project: ProjectView): Html = {
    val modules = if project == null then Seq.empty else project.modules
    if modules == null || modules.isEmpty then
      html"""<p>No modules found in this project.</p>"""
    else
      val modList = modules
      val rows = modList.map(buildRow)
      val total = modList.size
      html"""
        <div x-data="{ filter: '' }">
          <input type="search" x-model="filter" autofocus placeholder="Filter modules..."
                  class="module-filter"
                 aria-label="Filter modules">
           <small>$total modules</small>
          <table class="striped compact">
            <thead><tr><th>Module ID</th><th>Type</th><th>Version</th><th>#Deps</th></tr></thead>
            <tbody>$rows</tbody>
          </table>
        </div>
      """
  }

  private def versionStr(scalaVer: Option[String], platformVer: Option[String]): String = {
    val sv = scalaVer.filter(_.nonEmpty).getOrElse("-")
    platformVer.filter(_.nonEmpty).map(pv => s"$sv / $pv").getOrElse(sv)
  }

  private def buildRow(m: ModuleInfo): Html = {
    val (typeLabel, typeClass) = m.typeName match
      case "SCALA_JS_TEST"     => ("SCALAJS_TEST", "pico-color-jade-300")
      case "SCALA_NATIVE_TEST" => ("SCALANATIVE_TEST", "pico-color-lime-300")
      case "SCALA_TEST"        => ("SCALA_TEST", "pico-color-pink-300")
      case "JAVA_TEST"         => ("JAVA_TEST", "pico-color-cyan-300")
      case "SCALA_JS"          => ("SCALAJS", "pico-color-orange-400")
      case "SCALA_NATIVE"      => ("SCALANATIVE", "pico-color-green-400")
      case "SCALA"             => ("SCALA", "pico-color-red-400")
      case "JAVA"              => ("JAVA", "pico-color-blue-400")
      case other               => (other.toLowerCase, "")
    val lang =
      if m.scalaJsVersion.isDefined then versionStr(m.scalaVersion, m.scalaJsVersion)
      else if m.scalaNativeVersion.isDefined then versionStr(m.scalaVersion, m.scalaNativeVersion)
      else if m.scalaVersion.isDefined then m.scalaVersion.filter(_.nonEmpty).getOrElse("Scala 3")
      else if m.typeName.startsWith("JAVA") then "Java"
      else "?"
    val depCount = m.moduleDeps.size
    html"""
      <tr x-show="filter === '' || $$el.textContent.toLowerCase().includes(filter.toLowerCase())">
        <td>${m.id}</td>
        <td><mark class="$typeClass">$typeLabel</mark></td>
        <td>$lang</td>
        <td>$depCount</td>
      </tr>
    """
  }
}
