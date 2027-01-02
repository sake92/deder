package ba.sake.deder.zinc

import java.lang.module.ModuleFinder
import scala.math.Ordering.Implicits.infixOrderingOps

import dependency.ScalaParameters

case class JdkCompat(jdkVersion: Int, scalaVersion: String)

object JdkUtils {
  val docsUrl = "https://docs.scala-lang.org/overviews/jdk-compatibility/overview.html"
  private val minimumVersions = Seq(
    // 2.12
    JdkCompat(8, "2.12.0"),
    JdkCompat(11, "2.12.4"),
    JdkCompat(17, "2.12.15"),
    JdkCompat(21, "2.12.18"),
    JdkCompat(25, "2.12.21"),
    // 2.13
    JdkCompat(8, "2.13.0"),
    JdkCompat(17, "2.13.6"),
    JdkCompat(21, "2.13.11"),
    JdkCompat(25, "2.13.17"),
    JdkCompat(26, "2.13.18"),
    // 3
    JdkCompat(8, "3.0.0"),
    JdkCompat(11, "3.3.0"),
    JdkCompat(21, "3.3.1"),
    JdkCompat(25, "3.3.7"),
    JdkCompat(26, "3.3.8"),
    JdkCompat(27, "3.10.0"),
    JdkCompat(28, "3.10.1")
  ).sortBy(-_.jdkVersion)

  /** Modules of the JDK that runs the server. */
  lazy val moduleNames: Set[String] = {
    val names = Set.newBuilder[String]
    ModuleFinder.ofSystem().findAll().forEach(m => names += m.descriptor().name())
    names.result()
  }

  def getVersion(javaSpecVersion: String): Int = {
    if javaSpecVersion.startsWith("1.") then javaSpecVersion.split("\\.")(1).toInt
    else javaSpecVersion.toInt
  }

  /** javac fails with "release version 25 not supported", without saying which JDK it is or what to do. */
  def checkJavaVersion(javaVersion: String, jdkVersion: Int): Unit =
    if javaVersion.toIntOption.exists(_ > jdkVersion) then
      throw RuntimeException(
        s"`javaVersion` is $javaVersion, but JDK $jdkVersion can't compile for it. Set `javaHome` in deder.pkl to JDK $javaVersion or " +
          "newer, or put one first in `PATH` and run `deder shutdown`, to start the Deder server with it"
      )

  def checkCompat(jdkVersion: Int, scalaVersion: String): Unit = {
    val binaryVersion = ScalaParameters(scalaVersion).scalaBinaryVersion
    val relevantChecks = minimumVersions.filter(_.scalaVersion.startsWith(binaryVersion))
    relevantChecks.find(_.jdkVersion <= jdkVersion) match {
      case Some(jdkCompat) =>
        if versionTuple(scalaVersion) < versionTuple(jdkCompat.scalaVersion) then
          throw RuntimeException(
            s"Minimum scalaVersion required for JDK ${jdkVersion} is ${jdkCompat.scalaVersion} but you are using ${scalaVersion}\n" +
              s"Check docs at ${docsUrl}"
          )
      case None =>
        throw RuntimeException(
          s"No minimum JDK specified for scalaVersion=${scalaVersion} and jdkVersion=${jdkVersion}"
        )
    }
  }

  private def versionTuple(v: String): (Int, Int, Int) =
    val parts = v.split("\\.")
    (parts(0).toInt, parts(1).toInt, parts(2).toInt)
}

/*
INSTEAD OF THIS SCARY ERROR you get a nice, friendly error :)

[error] Compilation failed: error while loading AccessFlag,
class file /modules/java.base/java/lang/reflect/AccessFlag.class is broken, reading aborted with class java.lang.RuntimeException
bad constant pool index: 0 at pos: 5189
error while loading ElementType,
class file /modules/java.base/java/lang/annotation/ElementType.class is broken, reading aborted with class java.lang.RuntimeException
bad constant pool index: 0 at pos: 1220
[error] Compilation failed
 */
