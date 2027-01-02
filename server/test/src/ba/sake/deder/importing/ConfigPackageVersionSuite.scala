package ba.sake.deder.importing

import munit.FunSuite
import ba.sake.deder.importing.common.ConfigPackageVersion

class ConfigPackageVersionSuite extends FunSuite {

  test("a release uses its own config version, without looking up the latest one") {
    for version <- Seq("0.29.0", "1.0.0-rc.1") do
      assertEquals(ConfigPackageVersion.resolve(version, () => fail("looked up")), Some(version))
  }

  test("other servers have no config package, so they use the latest release") {
    for version <- Seq("0.29.1-SNAPSHOT", "1.0.0-SNAPSHOT", null) do
      assertEquals(ConfigPackageVersion.resolve(version, () => Some("0.29.0")), Some("0.29.0"))
    assertEquals(ConfigPackageVersion.resolve("0.29.1-SNAPSHOT", () => None), None)
  }

  test("the version is parsed from the URL of the latest release") {
    val releases = "https://github.com/sake92/deder/releases"
    assertEquals(ConfigPackageVersion.parseReleaseUrl(s"$releases/tag/v0.29.0"), Some("0.29.0"))
    assertEquals(ConfigPackageVersion.parseReleaseUrl(s"$releases/tag/early-access"), None)
    assertEquals(ConfigPackageVersion.parseReleaseUrl(releases), None)
  }
}
