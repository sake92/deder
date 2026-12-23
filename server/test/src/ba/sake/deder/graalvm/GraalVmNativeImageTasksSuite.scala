package ba.sake.deder.graalvm

class GraalVmNativeImageTasksSuite extends munit.FunSuite {

  test("argFileContent is read back as the same arguments") {
    val args = Seq(
      """-H:IncludeResources=\Qa/{{className}}.pkl\E|\Qb/b.txt\E""",
      """C:\my libs\a.jar;D:\b.jar""",
      """-Dx="quoted" 'single' #hash""",
      ""
    )
    val dir = os.temp.dir()
    // the java launcher reads the same argument file format as native-image
    val echo = dir / "Echo.java"
    os.write(
      echo,
      """public class Echo { public static void main(String[] args) { for (var a : args) System.out.println("[" + a + "]"); } }"""
    )
    val argFile = dir / "test.args"
    os.write(argFile, GraalVmNativeImageTasks.argFileContent(Seq(echo.toString) ++ args))
    val java = os.Path(System.getProperty("java.home")) / "bin/java"
    val res = os.proc(java, s"@$argFile").call()
    assertEquals(res.out.lines(), args.map(a => s"[$a]"))
  }
}
