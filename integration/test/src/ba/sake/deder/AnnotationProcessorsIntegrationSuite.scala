package ba.sake.deder

class AnnotationProcessorsIntegrationSuite extends BaseIntegrationSuite {

  private val exportedPackages = Seq("api", "file", "main", "model", "parser", "processing", "tree", "util")
  private val openedPackages = Seq("code", "comp")

  private val javacAccessOptions = {
    val exports = exportedPackages.map(p => s"--add-exports=jdk.compiler/com.sun.tools.javac.$p=ALL-UNNAMED")
    val opens = openedPackages.map(p => s"--add-opens=jdk.compiler/com.sun.tools.javac.$p=ALL-UNNAMED")
    exports ++ opens
  }

  test("ErrorProne reports bugs with the server's javac and with a forked one") {
    val serverProperties = Map("JAVA_OPTS" -> javacAccessOptions.mkString(" "))
    withTestProject("sample-projects/annotation-processors", serverProperties) { projectPath =>
      val javaHome = System.getProperty("java.home").replace('\\', '/')
      val configFile = projectPath / "deder.pkl"
      os.write.over(configFile, os.read(configFile).replace("__JAVA_HOME__", javaHome))

      Seq("in-process", "forked").foreach { moduleId =>
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile", "-m", moduleId)
        val allOut = res.out.text() + res.err.text()
        assert(allOut.contains("[DeadException] Exception created but not thrown"), s"$moduleId: $allOut")
        assert(res.exitCode != 0, s"$moduleId: $allOut")
      }
    }
  }
}
