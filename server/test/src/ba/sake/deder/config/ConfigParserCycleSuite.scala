package ba.sake.deder.config

import ba.sake.deder.RepoRoot
class ConfigParserCycleSuite extends munit.FunSuite {

  private val schema = (RepoRoot.path / "config" / "resources" / "ba" / "sake" / "deder" / "config" / "DederProject.pkl").toNIO.toUri

  private def parseBoth(body: String): Seq[Either[String, DederProject]] = {
    val dir = os.temp.dir()
    os.write(dir / "deder.pkl", s"""amends "$schema"\n\n$body""")
    val parser = ConfigParser(writeJson = false)
    Seq(parser.parse(dir / "deder.pkl"), parser.parseTrackingFiles(dir / "deder.pkl")._1)
  }

  private def assertCycleError(results: Seq[Either[String, DederProject]], expectedCycle: String)(using munit.Location) =
    results.foreach { result =>
      val err = result.left.getOrElse(fail(s"expected an error, got $result"))
      assert(err.contains(s"Cyclic module dependencies (in moduleDeps, javacAnnotationProcessorModuleDeps, scalacPluginModuleDeps or managedModules): $expectedCycle"), err)
    }

  test("reports a 2-module moduleDeps cycle instead of crashing") {
    assertCycleError(
      parseBoth(
        """local const app: ScalaModule = new { id = "app"; scalaVersion = "3.7.4"; moduleDeps { appTest } }
          |local const appTest: ScalaTestModule = new { id = "app-test"; scalaVersion = "3.7.4"; moduleDeps { app } }
          |modules { app; appTest }
          |""".stripMargin
      ),
      "app -> app-test -> app"
    )
  }

  test("reports a 3-module moduleDeps cycle") {
    assertCycleError(
      parseBoth(
        """local const a: ScalaModule = new { id = "a"; scalaVersion = "3.7.4"; moduleDeps { b } }
          |local const b: ScalaModule = new { id = "b"; scalaVersion = "3.7.4"; moduleDeps { c } }
          |local const c: ScalaModule = new { id = "c"; scalaVersion = "3.7.4"; moduleDeps { a } }
          |modules { a; b; c }
          |""".stripMargin
      ),
      "a -> b -> c -> a"
    )
  }

  test("reports a module depending on itself") {
    assertCycleError(
      parseBoth(
        """local const a: ScalaModule = new { id = "a"; scalaVersion = "3.7.4"; moduleDeps { a } }
          |modules { a }
          |""".stripMargin
      ),
      "a -> a"
    )
  }

  test("reports cycles through annotation processors and compiler plugins") {
    // easy to do by accident, with a processor in a template that the processor module uses too
    assertCycleError(
      parseBoth(
        """local const a: JavaModule = new { id = "a"; javacAnnotationProcessorModuleDeps { a } }
          |modules { a }
          |""".stripMargin
      ),
      "a -> a"
    )
    assertCycleError(
      parseBoth(
        """local const app: ScalaModule = new { id = "app"; scalaVersion = "3.7.4"; scalacPluginModuleDeps { plugin } }
          |local const plugin: ScalaModule = new { id = "plugin"; scalaVersion = "3.7.4"; moduleDeps { app } }
          |modules { app; plugin }
          |""".stripMargin
      ),
      "app -> plugin -> app"
    )
  }

  test("reports a BOM that lists itself") {
    assertCycleError(
      parseBoth(
        """local const bom: BomModule = new { id = "bom"; managedModules { bom } }
          |modules { bom }
          |""".stripMargin
      ),
      "bom -> bom"
    )
  }

  test("acyclic moduleDeps still parse") {
    parseBoth(
      """local const a: ScalaModule = new { id = "a"; scalaVersion = "3.7.4" }
        |local const b: ScalaModule = new { id = "b"; scalaVersion = "3.7.4"; moduleDeps { a } }
        |modules { a; b }
        |""".stripMargin
    ).foreach(r => assert(r.isRight, r.left.getOrElse("")))
  }

  test("recursion in Pkl code is reported as a config error, not a crash") {
    parseBoth(
      """const local function f(n: Int): String = f(n + 1)
        |modules { new ScalaModule { id = "a"; scalaVersion = f(0) } }
        |""".stripMargin
    ).foreach { result =>
      val err = result.left.getOrElse(fail(s"expected an error, got $result"))
      assert(err.toLowerCase.contains("stack overflow"), err)
    }
  }

  test("config that doesn't match the server's schema is a config error, not a crash") {
    // valid Pkl, but not a DederProject (e.g. deder.pkl amends another DederProject.pkl version than the server's)
    val dir = os.temp.dir()
    os.write(dir / "deder.pkl", "foo = 1\n")
    val parser = ConfigParser(writeJson = false)
    Seq(parser.parse(dir / "deder.pkl"), parser.parseTrackingFiles(dir / "deder.pkl")._1).foreach { result =>
      val err = result.left.getOrElse(fail(s"expected an error, got $result"))
      assert(err.contains("Failed to parse config file"), err)
      assert(err.contains("does not match"), err)
    }
  }
}
