package ba.sake.deder.deps

import coursierapi.Dependency as CoursierDependency

class DepTreeArtifactFilesSuite extends munit.FunSuite {

  private val repo = os.root / "cache" / "https" / "repo1.maven.org" / "maven2"

  private def dep(org: String, name: String, version: String) = CoursierDependency.of(org, name, version)

  private def file(org: String, name: String, version: String, suffix: String = ".jar") =
    repo / os.SubPath(org.replace('.', '/')) / name / version / s"$name-$version$suffix"

  test("files are matched by repository layout, not by position") {
    val asm = dep("org.ow2.asm", "asm", "9.10.1")
    val pomOnly = dep("org.example", "bom", "1.0.0")
    val truffle = dep("org.graalvm.truffle", "truffle-api", "25.0.1")
    // a POM-only dependency has no file, so positions are shifted
    val files = Seq(file("org.graalvm.truffle", "truffle-api", "25.0.1"), file("org.ow2.asm", "asm", "9.10.1"))

    val result = DependencyResolver.mainArtifactFiles(Seq(asm, pomOnly, truffle), files)

    assertEquals(
      result,
      Map(
        "org.ow2.asm:asm:9.10.1" -> file("org.ow2.asm", "asm", "9.10.1"),
        "org.graalvm.truffle:truffle-api:25.0.1" -> file("org.graalvm.truffle", "truffle-api", "25.0.1")
      )
    )
  }

  test("the main artifact wins over sources and javadoc") {
    val asm = dep("org.ow2.asm", "asm", "9.10.1")
    val main = file("org.ow2.asm", "asm", "9.10.1")
    val files = Seq(file("org.ow2.asm", "asm", "9.10.1", "-sources.jar"), main)

    assertEquals(DependencyResolver.mainArtifactFiles(Seq(asm), files), Map("org.ow2.asm:asm:9.10.1" -> main))
  }

  test("same name and version under a different organization does not match") {
    val a = dep("org.a", "core", "1.0.0")
    val files = Seq(file("org.b", "core", "1.0.0"))

    assertEquals(DependencyResolver.mainArtifactFiles(Seq(a), files), Map.empty)
  }

  test("an artifact whose name extends another one's does not match it") {
    val asm = dep("org.ow2.asm", "asm", "9.10.1")
    val files = Seq(repo / "org" / "ow2" / "asm" / "asm" / "9.10.1" / "asm-commons-9.10.1.jar")

    assertEquals(DependencyResolver.mainArtifactFiles(Seq(asm), files), Map.empty)
  }

  test("a timestamped SNAPSHOT file matches its SNAPSHOT version") {
    val core = dep("org.example", "core", "1.0-SNAPSHOT")
    val snapshotDir = repo / "org" / "example" / "core" / "1.0-SNAPSHOT"
    val main = snapshotDir / "core-1.0-20260101.120000-1.jar"
    val files = Seq(snapshotDir / "core-1.0-20260101.120000-1-sources.jar", main)

    assertEquals(DependencyResolver.mainArtifactFiles(Seq(core), files), Map("org.example:core:1.0-SNAPSHOT" -> main))
  }

  test("dependencies are paired with their own files, without the POM-only ones") {
    val pomOnly = dep("org.example", "bom", "1.0.0")
    val asm = dep("org.ow2.asm", "asm", "9.10.1")
    val truffle = dep("org.graalvm.truffle", "truffle-api", "25.0.1")
    val asmFile = file("org.ow2.asm", "asm", "9.10.1")
    val truffleFile = file("org.graalvm.truffle", "truffle-api", "25.0.1")

    assertEquals(
      DependencyResolver.withArtifactFiles(Seq(pomOnly, asm, truffle), Seq(truffleFile, asmFile)),
      Seq(asm -> asmFile, truffle -> truffleFile)
    )
  }

  test("a dependency with a classifier is paired with the file that has it") {
    val main = dep("org.example", "core", "1.0.0")
    val linux = dep("org.example", "core", "1.0.0").withClassifier("linux")
    val mainFile = file("org.example", "core", "1.0.0")
    val linuxFile = file("org.example", "core", "1.0.0", "-linux.jar")

    assertEquals(
      DependencyResolver.withArtifactFiles(Seq(main, linux), Seq(linuxFile, mainFile)),
      Seq(main -> mainFile, linux -> linuxFile)
    )
  }
}
