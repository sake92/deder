package ba.sake.deder.bsp

import ba.sake.deder.RepoRoot
import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.BuildTargetEventKind
import ch.epfl.scala.bsp4j.BuildTargetEventKind.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.DederModule

class BspTargetChangesSuite extends munit.FunSuite {

  private val rootUri = "file:///project/"
  private val schema = (RepoRoot.path / "config" / "resources" / "ba" / "sake" / "deder" / "config" / "DederProject.pkl").toNIO.toUri

  private def modules(modulesBlock: String): Seq[DederModule] = {
    val dir = os.temp.dir()
    os.write(dir / "deder.pkl", s"""amends "$schema"\n\nmodules {\n$modulesBlock\n}\n""")
    val parsed = ConfigParser(writeJson = false).parse(dir / "deder.pkl")
    assert(parsed.isRight, parsed.left.toOption.getOrElse(""))
    parsed.toOption.get.modules.asScala.toSeq
  }

  private def scalaModule(id: String, extra: String = "") =
    s"""  new ScalaModule { id = "$id"; scalaVersion = "3.7.1" $extra }"""

  private def changes(oldModules: Seq[DederModule], newModules: Seq[DederModule]): Seq[(BuildTargetEventKind, String)] =
    BspTargetChanges.events(oldModules, newModules, rootUri).map { e =>
      e.getKind -> e.getTarget.getUri.stripPrefix(s"$rootUri#")
    }

  private val coreApp = modules(Seq(scalaModule("core"), scalaModule("app")).mkString("\n"))

  test("no previous modules: every visible module is CHANGED") {
    assertEquals(changes(Seq.empty, coreApp), Seq(CHANGED -> "app", CHANGED -> "core"))
  }

  test("identical config: no events") {
    val same = modules(Seq(scalaModule("core"), scalaModule("app")).mkString("\n"))
    assertEquals(changes(coreApp, same), Seq.empty)
  }

  test("added, removed and changed modules, sorted by kind then id") {
    val updated = modules(
      Seq(
        scalaModule("core", """; deps { "org.jsoup:jsoup:1.21.1" }"""), // changed
        scalaModule("lib"), // added
        scalaModule("api") // added
      ).mkString("\n") // app removed
    )
    assertEquals(
      changes(coreApp, updated),
      Seq(CREATED -> "api", CREATED -> "lib", DELETED -> "app", CHANGED -> "core")
    )
  }

  test("modules hidden from BSP are ignored") {
    val withHidden = modules(Seq(scalaModule("core"), scalaModule("app"), scalaModule("internal", "; bspVisible = false")).mkString("\n"))
    assertEquals(changes(coreApp, withHidden), Seq.empty)
  }
}
