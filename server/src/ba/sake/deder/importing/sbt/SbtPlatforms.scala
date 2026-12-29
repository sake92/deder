package ba.sake.deder.importing.sbt

private[sbt] object SbtPlatforms {

  /** The plugin adds this library, JVM projects that only have something else from Scala.js don't have it. */
  def isScalaJs(pe: ExportedProjectExportFile): Boolean =
    pe.plugins.exists(_.contains("ScalaJSPlugin")) &&
      pe.externalDependencies.exists(d => d.organization == "org.scala-js" && d.name.startsWith("scalajs-library"))

  def isScalaNative(pe: ExportedProjectExportFile): Boolean =
    pe.plugins.exists(_.contains("ScalaNativePlugin")) &&
      pe.externalDependencies.exists(d => d.organization == "org.scala-native" && d.name.startsWith("nativelib"))
}
