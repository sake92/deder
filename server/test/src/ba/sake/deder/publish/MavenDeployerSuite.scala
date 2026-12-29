package ba.sake.deder.publish

import ba.sake.deder.core.DederException

class MavenDeployerSuite extends munit.FunSuite {

  private val pom = PomSettings("com.example", "lib_3", "1.0.0-SNAPSHOT")
  private val dir = os.temp.dir()

  private def artifact(name: String) = {
    val a = MavenDeployer.deployArtifact(pom, dir / name)
    (a.classifier, a.extension)
  }

  test("main artifact and POM have no classifier") {
    assertEquals(artifact("lib_3-1.0.0-SNAPSHOT.jar"), ("", "jar"))
    assertEquals(artifact("lib_3-1.0.0-SNAPSHOT.pom"), ("", "pom"))
  }

  test("classifier comes after the version") {
    assertEquals(artifact("lib_3-1.0.0-SNAPSHOT-sources.jar"), ("sources", "jar"))
    assertEquals(artifact("lib_3-1.0.0-SNAPSHOT-javadoc.jar"), ("javadoc", "jar"))
  }

  test("a file of another artifact is refused") {
    intercept[DederException](artifact("other-1.0.0-SNAPSHOT.jar"))
  }

  test("401 names the env vars that hold the credentials") {
    val msg = PublishErrors.httpFailure("my-nexus", "https://nexus.example.com/releases", 401, "HTTP Status: 401")
    assert(msg.contains("DEDER_MY_NEXUS_USERNAME"), msg)
    assert(msg.contains("DEDER_MY_NEXUS_PASSWORD"), msg)
    assert(msg.endsWith("\nHTTP Status: 401"), msg)
  }

  test("409 suggests bumping the version") {
    val msg = PublishErrors.httpFailure("nexus", "https://nexus.example.com/releases", 409, "")
    assert(msg.contains("bump the version"), msg)
    assert(!msg.endsWith("\n"), msg)
  }
}
