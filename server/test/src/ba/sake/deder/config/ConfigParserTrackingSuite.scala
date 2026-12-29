package ba.sake.deder.config

import ba.sake.deder.RepoRoot
class ConfigParserTrackingSuite extends munit.FunSuite {

  private val schema = (RepoRoot.path / "config" / "resources" / "ba" / "sake" / "deder" / "config" / "DederProject.pkl").toNIO.toUri

  private def project(files: (String, String)*): os.Path = {
    val dir = os.temp.dir()
    files.foreach((name, content) => os.write(dir / os.RelPath(name), content, createFolders = true))
    dir
  }

  private val deder =
    s"""amends "$schema"
       |
       |import "versions.pkl" as versions
       |
       |modules {
       |  new ScalaModule { id = "app"; scalaVersion = versions.scala }
       |}
       |""".stripMargin

  test("tracks deder.pkl and local .pkl files it imports, transitively") {
    val dir = project(
      "deder.pkl" -> deder,
      "versions.pkl" -> """import "nested/base.pkl" as base
                          |scala = base.scala
                          |""".stripMargin,
      "nested/base.pkl" -> """scala = "3.7.1"""",
      "unrelated.pkl" -> """x = 1"""
    )
    val (result, files) = ConfigParser(writeJson = false).parseTrackingFiles(dir / "deder.pkl")
    assert(result.isRight, result.left.toOption.getOrElse(""))
    val local = files.filter(_.startsWith(dir))
    // the Pkl project files are tracked even before they exist, so creating one reloads the project
    assertEquals(
      local,
      Set(dir / "deder.pkl", dir / "versions.pkl", dir / "nested" / "base.pkl", dir / "PklProject", dir / "PklProject.deps.json")
    )
  }

  test("tracks imported files even when evaluation fails, so fixing them can trigger a reload") {
    val dir = project(
      "deder.pkl" -> deder,
      "versions.pkl" -> """scala = 42 +""" // syntax error
    )
    val (result, files) = ConfigParser(writeJson = false).parseTrackingFiles(dir / "deder.pkl")
    assert(result.isLeft)
    assert(files.contains(dir / "versions.pkl"), files)
  }
}
