package ba.sake.deder.core

import scala.util.Properties
import ba.sake.deder.plugin.Hashable
import ba.sake.deder.plugin.internal.HashUtils

object JvmUtils {

  /** Identifies a JDK by its `release` file (vendor, version, build), like the default `os.Path` hash independent of
    * where the JDK is. Hashing all of its files takes many seconds on every build. A JDK without that file is
    * identified by its path.
    */
  val javaHomeHashable: Hashable[Option[os.Path]] = Hashable.optionHashable(using { javaHome =>
    val releaseFile = javaHome / "release"
    if os.isFile(releaseFile) then HashUtils.hashPath(releaseFile)
    else HashUtils.hashStr(javaHome.toString)
  })

  def javaBinary(javaHome: Option[os.Path]): String =
    javaHome.map(home => (home / "bin" / executableName("java")).toString).getOrElse("java")

  def javaBinary(javaHome: Option[os.Path], fallbackToEnvironment: Boolean): String = {
    val environmentJavaHome =
      if fallbackToEnvironment then Option(System.getenv("JAVA_HOME")).filter(_.nonEmpty).map(os.Path(_))
      else None
    val selectedJavaHome = javaHome.orElse(environmentJavaHome)
    javaBinary(selectedJavaHome)
  }

  def jshellBinary(javaHome: Option[os.Path]): String =
    javaHome.map(home => (home / "bin" / executableName("jshell")).toString).getOrElse("jshell")

  private def executableName(name: String): String =
    if Properties.isWin then s"$name.exe" else name
}
