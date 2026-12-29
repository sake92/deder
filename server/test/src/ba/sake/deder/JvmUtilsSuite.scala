package ba.sake.deder

import scala.util.Properties
import ba.sake.deder.core.*

class JvmUtilsSuite extends munit.FunSuite {

  private val fakeJdk = os.pwd / "fake-jdk"
  private val javaExecutable = if Properties.isWin then "java.exe" else "java"
  private val jshellExecutable = if Properties.isWin then "jshell.exe" else "jshell"

  test("javaBinary uses the configured JDK home") {
    assertEquals(JvmUtils.javaBinary(Some(fakeJdk)), (fakeJdk / "bin" / javaExecutable).toString)
  }

  test("javaBinary uses PATH when no JDK home is configured") {
    assertEquals(JvmUtils.javaBinary(None), "java")
  }

  test("jshellBinary uses the configured JDK home") {
    assertEquals(JvmUtils.jshellBinary(Some(fakeJdk)), (fakeJdk / "bin" / jshellExecutable).toString)
  }

  private def fakeJdk(version: String): os.Path = {
    val jdk = os.temp.dir(prefix = "deder-jdk-")
    os.write(jdk / "release", s"""JAVA_VERSION="$version"\n""")
    os.write(jdk / "lib/modules", "a big file", createFolders = true)
    jdk
  }

  private def hash(jdk: os.Path): String = JvmUtils.javaHomeHashable.hash(Some(jdk))

  test("javaHome hash changes with the JDK's release, not with its location or other files") {
    val jdk = fakeJdk("21.0.1")
    val before = hash(jdk)
    os.write.over(jdk / "lib/modules", "changed")
    assertEquals(hash(jdk), before)
    assertEquals(hash(fakeJdk("21.0.1")), before)
    assertNotEquals(hash(fakeJdk("21.0.2")), before)
  }

  test("javaHome hash of a JDK without a release file is its path") {
    val (first, second) = (os.temp.dir(), os.temp.dir())
    assertEquals(hash(first), hash(first))
    assertNotEquals(hash(first), hash(second))
    assertNotEquals(hash(first), JvmUtils.javaHomeHashable.hash(None))
  }
}
