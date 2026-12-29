package ba.sake.deder.coretasks

import java.io.File
import java.util.Properties
import java.util.zip.ZipFile
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ba.sake.deder.core.*
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}

object ScalafixUtils {

  private val ScalaVersionRegex = """(\d+)\.(\d+)\.(\d+).*""".r
  private val Scala3KeyRegex = """scala3(\d+)""".r

  /** Picks the scalafix-cli Scala version closest to the user's Scala version.
    *
    * `scalaVersions` are the `scalaXY` entries of `scalafix-interfaces.properties` (e.g. `scala39 -> 3.9.0`), which list
    * the Scala versions a given Scalafix release is published for. They change between Scalafix releases.
    */
  def scalafixCliScalaVersion(scalaVersion: String, scalaVersions: Map[String, String]): String = {
    def scala2Fallback = scalaVersions.get("scala213").orElse(scalaVersions.get("scala212"))
    val picked = scalaVersion match {
      case ScalaVersionRegex(major, minor, _) if major == "3" =>
        val scala3ByMinor = scalaVersions.collect { case (Scala3KeyRegex(m), v) => m.toInt -> v }
        val userMinor = minor.toInt
        scala3ByMinor
          .get(userMinor)
          // nearest older minor (e.g. 3.4 -> 3.3), else the newest one for versions newer than the matrix
          .orElse(scala3ByMinor.filter(_._1 < userMinor).maxByOption(_._1).map(_._2))
          .orElse(scala3ByMinor.minByOption(_._1).map(_._2))
      case ScalaVersionRegex(major, minor, _) => scalaVersions.get(s"scala$major$minor").orElse(scala2Fallback)
      case _                                   => scala2Fallback
    }
    picked.getOrElse(
      throw DederException(s"Could not determine a scalafix-cli Scala version for Scala $scalaVersion")
    )
  }

  /** Reads the `scalaXY` version constants from `scalafix-interfaces.properties` in the scalafix-interfaces JAR. */
  def readScalaVersions(scalafixInterfacesJar: os.Path): Map[String, String] =
    Using.resource(new ZipFile(scalafixInterfacesJar.toIO)) { zf =>
      val entry = Option(zf.getEntry("scalafix-interfaces.properties")).getOrElse(
        throw DederException(s"scalafix-interfaces.properties not found in $scalafixInterfacesJar")
      )
      val props = new Properties()
      Using.resource(zf.getInputStream(entry))(props.load)
      props.asScala.toMap.filter((k, _) => k.matches("""scala\d+"""))
    }

  /** Resolves the scalafix-cli Maven dependency string for the given Scalafix and Scala versions. */
  def scalafixDep(scalafixVersion: String, scalaVersion: String, dependencyResolver: DependencyResolverApi): String = {
    val interfacesJar = dependencyResolver.fetchFile(
      Dependency.make(s"ch.epfl.scala:scalafix-interfaces:$scalafixVersion,intransitive", scalaVersion)
    )
    val cliScalaVersion = scalafixCliScalaVersion(scalaVersion, readScalaVersions(interfacesJar))
    s"ch.epfl.scala:scalafix-cli_$cliScalaVersion:$scalafixVersion"
  }

  /** Builds scalafix CLI arguments */
  def buildArgs(
      scalaVersion: String,
      scalacOptions: Seq[String],
      compileClasspath: Seq[os.Path],
      semanticdbDir: os.Path,
      sourcePaths: Seq[String],
      extraArgs: Seq[String]
  ): Seq[String] = {
    val scalafixClasspath = (compileClasspath.appended(semanticdbDir)).mkString(File.pathSeparator)
    val scalacOptionsArgs =
      if scalacOptions.nonEmpty then Seq("--scalac-options", scalacOptions.mkString(","))
      else Seq.empty

    Seq(
      "--sourceroot",
      DederGlobals.projectRootDir.toString,
      "--classpath",
      scalafixClasspath,
      "--scala-version",
      scalaVersion
    ) ++ scalacOptionsArgs ++ sourcePaths ++ extraArgs
  }
}
