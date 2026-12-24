package ba.sake.deder

class ReplIntegrationSuite extends BaseIntegrationSuite {

  // the REPL's own classpath differs: compiler only, scala3-repl since 3.8, without the Scala library since 3.9
  for scalaVersion <- Seq("2.13.16", "3.7.4", "3.8.1", "3.9.0") do
    test(s"repl starts without errors and sees the module's classes, Scala $scalaVersion") {
      withTestProject("sample-projects/multi") { projectPath =>
        val pkl = projectPath / "deder.pkl"
        os.write.over(
          pkl,
          s"""${os.read.lines(pkl).head}
             |modules { new ScalaModule { id = "app"; scalaVersion = "$scalaVersion" } }
             |""".stripMargin
        )
        os.write(projectPath / "app/src/Answer.scala", "package app\nobject Answer { def half = 21 }\n", createFolders = true)
        val res = os
          .proc("java", "-jar", dederClientPath, "exec", "-t", "repl", "-m", "app")
          .call(
            cwd = projectPath,
            env = Map("NO_COLOR" -> "1"),
            stdin = "println(\"answer=\" + app.Answer.half * 2)\n:quit\n",
            mergeErrIntoOut = true,
            check = false
          )
        val output = res.out.text()
        assertEquals(res.exitCode, 0, output)
        assert(output.contains("answer=42"), output)
        assert(!output.toLowerCase.contains("error") && !output.contains("Exception"), output)
      }
    }
}
