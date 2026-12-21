package ba.sake.deder.deps

class VersionUpdatesSuite extends munit.FunSuite {

  test("groups newer versions into patch, minor and major") {
    val available = Seq("1.0.0", "1.0.1", "1.0.2", "1.1.0", "1.2.3", "2.0.0", "3.1.0")
    assertEquals(
      VersionUpdates.find("1.0.1", available),
      AvailableUpdates(patch = Some("1.0.2"), minor = Some("1.2.3"), major = Some("3.1.0"))
    )
  }

  test("no updates when current is the newest") {
    assert(VersionUpdates.find("2.0.0", Seq("1.0.0", "2.0.0")).isEmpty)
  }

  test("the patch group is the LTS update") {
    val available = Seq("3.9.0", "3.9.1", "3.9.2", "3.10.0", "3.10.1")
    assertEquals(
      VersionUpdates.find("3.9.0", available),
      AvailableUpdates(patch = Some("3.9.2"), minor = Some("3.10.1"), major = None)
    )
  }

  test("compares versions numerically, not as strings") {
    assertEquals(VersionUpdates.find("0.9.5", Seq("0.9.10", "0.9.9")).patch, Some("0.9.10"))
  }

  test("hides pre-releases unless the current version is one") {
    val available = Seq("1.0.0", "1.1.0-RC1", "2.0.0-M1", "2.0.0-alpha.1", "1.0.1-SNAPSHOT")
    assert(VersionUpdates.find("1.0.0", available).isEmpty)
    assertEquals(
      VersionUpdates.find("1.1.0-M1", available),
      AvailableUpdates(patch = Some("1.1.0-RC1"), minor = None, major = Some("2.0.0-M1"))
    )
  }

  test("pre-release detection") {
    Seq("1.0.0-RC1", "1.0.0-M2", "2.0.0-alpha.1", "1.0-beta3", "1.0-SNAPSHOT", "3.8.1-bin-20251201-NIGHTLY")
      .foreach(v => assert(VersionUpdates.isPreRelease(v), v))
    Seq("1.0.0", "33.0.0-jre", "33.0.0-android", "5.6.15.Final", "2.13.18")
      .foreach(v => assert(!VersionUpdates.isPreRelease(v), v))
  }

  test("skips date-like versions, unless the current one is date-like too") {
    assertEquals(VersionUpdates.find("2.18.0", Seq("2.19.0", "20030203.000550")).major, None)
    assertEquals(VersionUpdates.find("20030203.000550", Seq("20040101.000000")).major, Some("20040101.000000"))
  }

  test("versions with fewer parts") {
    assertEquals(
      VersionUpdates.find("1.2", Seq("1.2.1", "1.3", "2")),
      AvailableUpdates(patch = Some("1.2.1"), minor = Some("1.3"), major = Some("2"))
    )
  }
}
