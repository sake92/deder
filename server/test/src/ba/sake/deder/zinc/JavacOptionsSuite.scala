package ba.sake.deder.zinc

import javax.tools.ToolProvider
import ba.sake.deder.publish.DocGenerator

class JavacOptionsSuite extends munit.FunSuite {

  private val jdkExport = "jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED"

  private def writeSource(dir: os.Path): os.Path = {
    val file = dir / "src/demo/Lib.java"
    os.write(file, "package demo;\npublic class Lib { public com.sun.tools.javac.util.Context c; }", createFolders = true)
    file
  }

  for options <- Seq(Seq(s"--add-exports=$jdkExport"), Seq("-g", "--add-exports", jdkExport)) do
    test(s"javac and javadoc accept the JDK internals exported by ${options.mkString(" ")}") {
      val dir = os.temp.dir()
      val source = writeSource(dir)
      val args = options ++ JavacOptions.forJavaVersion("21", options) ++ Seq("-d", (dir / "classes").toString, source.toString)
      val out = new java.io.ByteArrayOutputStream()
      assertEquals(ToolProvider.getSystemJavaCompiler.run(null, out, out, args*), 0, out.toString)

      DocGenerator.javadoc(Seq(source), Seq.empty, dir / "docs", JavacOptions.forJavadoc(options))
      assert(os.exists(dir / "docs/demo/Lib.html"))
    }

  test("--release stays when no JDK module is changed") {
    for options <- Seq(Seq("-Xlint"), Seq("--add-exports=my.app/internal=ALL-UNNAMED"), Seq("--add-modules", "java.sql")) do
      assertEquals(JavacOptions.forJavaVersion("17", options), Seq("--release", "17"))
  }

  test("Java 8 gets -source and -target, it doesn't have --release") {
    assertEquals(JavacOptions.forJavaVersion("8", Seq.empty, isJava8 = true), Seq("-source", "8", "-target", "8"))
  }

  test("debug info is on, unless javacOptions say otherwise") {
    assertEquals(JavacOptions.withDebugInfo(Seq("-Xlint")), Seq("-g", "-Xlint"))
    for options <- Seq(Seq("-g"), Seq("-Xlint", "-g:none"), Seq("-g:source,lines")) do
      assertEquals(JavacOptions.withDebugInfo(options), options)
  }

  test("a class from a JDK module that is not loaded gets a hint") {
    def hint(className: String) = JavacOptions.missingModuleHint(new NoClassDefFoundError(className))
    assert(hint("jdk/incubator/vector/Vector").exists(_.contains("--add-modules=jdk.incubator.vector")))
    assertEquals(hint("java/lang/String"), None) // loaded
    assertEquals(hint("com/example/Missing"), None)
    assertEquals(hint(null), None)
  }

  test("javadoc gets only the options about modules") {
    assertEquals(
      JavacOptions.forJavadoc(Seq("-Xlint", "--add-modules", "java.sql", "-parameters", "--add-reads=a=b")),
      Seq("--add-modules=java.sql", "--add-reads=a=b")
    )
  }
}
