package ba.sake.deder.deps

import scala.jdk.CollectionConverters.*
import dependency.api.ops.*
import ba.sake.tupson.*

class NativeScalalibExclusionSuite extends munit.FunSuite {

  test("Scala 3.8+ excludes the Scala 2.13 native stdlib") {
    assertEquals(
      PlatformDependencies.nativeScalalibExclusion("3.9.0", "0.5.13"),
      Some(",exclude=org.scala-native%scalalib_native0.5_2.13")
    )
    assertEquals(
      PlatformDependencies.nativeScalalibExclusion("3.10.1", "0.5.13"),
      Some(",exclude=org.scala-native%scalalib_native0.5_2.13")
    )
    assertEquals(
      PlatformDependencies.nativeScalalibExclusion("3.8.0-RC1", "0.5.13"),
      Some(",exclude=org.scala-native%scalalib_native0.5_2.13")
    )
  }

  test("Scala 2.13 excludes the Scala 3 native stdlib") {
    assertEquals(
      PlatformDependencies.nativeScalalibExclusion("2.13.18", "0.5.13"),
      Some(",exclude=org.scala-native%scalalib_native0.5_3")
    )
  }

  test("Scala 3 before 3.8 uses the 2.13 stdlib, so nothing is excluded") {
    assertEquals(PlatformDependencies.nativeScalalibExclusion("3.7.4", "0.5.13"), None)
    assertEquals(PlatformDependencies.nativeScalalibExclusion("3.3.7", "0.5.13"), None)
  }

  test("exclusion reaches Coursier and survives the JSON round trip") {
    val exclusion = PlatformDependencies.nativeScalalibExclusion("3.9.0", "0.5.13").get
    val dep = Dependency.make(
      s"com.lihaoyi::utest::0.9.1,exclude=org.foo%bar${exclusion}",
      "3.9.0",
      Some("native0.5")
    )
    val roundTripped = dep.toJson().parseJson[Dependency]
    Seq(dep, roundTripped).foreach { d =>
      val excluded = d.applied.toCs.getExclusions.asScala.map(e => s"${e.getKey}:${e.getValue}").toSet
      assertEquals(excluded, Set("org.foo:bar", "org.scala-native:scalalib_native0.5_2.13"))
    }
  }
}
