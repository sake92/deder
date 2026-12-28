package ba.sake.deder

class WatchConfigErrorSuite extends BaseIntegrationSuite {

  private val configError = "Project state is not available"

  test("a watch shows an error in deder.pkl right away, and runs again when it is fixed") {
    withTestProject("sample-projects/multi") { projectPath =>
      val dederPkl = projectPath / "deder.pkl"
      val original = os.read(dederPkl)
      withWatch(projectPath) { (_, out) =>
        await("the first run did not end", out)(out().contains("in watch mode"))
        os.write.over(dederPkl, original + "\n}")
        await("the error is not shown", out)(out().contains(configError))
        val runs = countRuns(out())
        // the same config as before the error
        os.write.over(dederPkl, original)
        await("no rerun after the fix", out)(countRuns(out()) > runs)
        assertEquals(out().split(configError, -1).length - 1, 1, out())
      }
    }
  }

  test("a watch started with an error in deder.pkl fails, instead of waiting forever") {
    withTestProject("sample-projects/multi") { projectPath =>
      os.write.append(projectPath / "deder.pkl", "\n}")
      withWatch(projectPath) { (process, out) =>
        await("the watch did not end", out)(!process.isAlive())
        assert(process.exitCode() != 0, out())
        assert(out().contains(configError), out())
      }
    }
  }

  private def countRuns(out: String): Int = out.split("in watch mode", -1).length - 1

  private def await(what: String, out: () => String)(condition: => Boolean): Unit = {
    val deadline = System.currentTimeMillis() + 120_000
    while !condition && System.currentTimeMillis() < deadline do Thread.sleep(100)
    assert(condition, s"$what, output:\n${out()}")
  }

  private def withWatch(projectPath: os.Path)(test: (os.SubProcess, () => String) => Unit): Unit = {
    // in .deder/logs, which is not watched
    val outFile = projectPath / ".deder/logs/watch.txt"
    os.makeDir.all(outFile / os.up)
    val process = os
      .proc("java", "-jar", dederClientPath, "exec", "-t", "compile", "-m", "common", "--watch")
      .spawn(cwd = projectPath, stdout = outFile, mergeErrIntoOut = true)
    try test(process, () => os.read(outFile))
    finally process.destroy()
  }
}
