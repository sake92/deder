package ba.sake.deder

class WatchFirstRunSuite extends BaseIntegrationSuite {

  test("a file changed during the first run of a watch causes a rerun") {
    withTestProject("sample-projects/multi") { projectPath =>
      val sources = projectPath / "common/src"
      // enough code that the first compilation is still running when the other file is written
      val slowSource = (1 to 300).map(i => s"class Slow$i { def f(x: Int) = List(x).map(_ + $i).sum }").mkString("\n")
      os.write(sources / "Slow.scala", slowSource)
      // in .deder/logs, which is not watched
      val outFile = projectPath / ".deder/logs/watch.txt"
      os.makeDir.all(outFile / os.up)
      val watch = os
        .proc("java", "-jar", dederClientPath, "exec", "-t", "compile", "-m", "common", "--watch")
        .spawn(cwd = projectPath, stdout = outFile, mergeErrIntoOut = true)
      def out = os.read(outFile)
      def await(what: String)(condition: => Boolean): Unit = {
        val deadline = System.currentTimeMillis() + 120_000
        while !condition && System.currentTimeMillis() < deadline do Thread.sleep(20)
        assert(condition, s"$what, output:\n$out")
      }
      try {
        await("the first compilation did not start")(out.contains("Compiling"))
        os.write(sources / "Late.scala", "class Late")
        assert(!out.contains("in watch mode"), s"the first run ended too early:\n$out")
        val lateClass = projectPath / ".deder/out/common/compile/classes/Late.class"
        await("Late.scala was not compiled")(os.exists(lateClass))
      } finally watch.destroy()
    }
  }
}
