package ba.sake.deder

import ba.sake.deder.core.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.DederModule

class ModulePathsSuite extends munit.FunSuite {

  // the "uber-test" module has a nested root: uber/test
  private lazy val module: DederModule = {
    val configFile = RepoRoot.path / "server/test/resources/sample-projects/multi/deder.pkl"
    val parsed = ConfigParser(writeJson = false).parse(configFile)
    val modules = parsed.fold(err => fail(err), _.modules)
    modules.stream().filter(_.root == "uber/test").findFirst().get()
  }

  private val root = os.temp.dir()

  private def inProject[T](f: => T): T = ProjectContext.run(ProjectContext(root))(f)

  test("relative paths resolve from the module root") {
    inProject {
      assertEquals(ModulePaths.resolve(module, "conf/shade.rules"), root / "uber/test/conf/shade.rules")
      assertEquals(ModulePaths.resolveInProject(module, "sources", "../shared").absPath, root / "uber/shared")
    }
  }

  test("absolute paths are used as they are") {
    inProject {
      val dir = root / "shared/src"
      assertEquals(ModulePaths.resolveInProject(module, "sources", dir.toString).absPath, dir)
    }
  }

  test("paths outside the project fail, naming the module and the setting") {
    inProject {
      for path <- Seq("../../../shared", (root / os.up / "shared").toString) do
        val error = intercept[DederException](ModulePaths.resolveInProject(module, "sources", path))
        assert(error.getMessage.contains(s"Path `$path` in `sources` of module `${module.id}`"), error.getMessage)
        assert(error.getMessage.contains("outside the project"), error.getMessage)
    }
  }

  test("a path that must be absolute fails when it is relative") {
    val error = intercept[DederException](ModulePaths.absolute(module, "javaHome", "jdk"))
    assert(error.getMessage.contains(s"`javaHome` of module `${module.id}` must be an absolute path"), error.getMessage)
    assertEquals(ModulePaths.absolute(module, "javaHome", root.toString), root)
  }
}
