package ba.sake.deder.compilation

import java.util.jar.{Attributes, JarOutputStream, Manifest}
import java.util.zip.ZipEntry
import munit.FunSuite

class JavaModulesSuite extends FunSuite {

  private val dir = os.temp.dir()

  /** A JAR with the package `javassist`. */
  private def jar(fileName: String, automaticModuleName: Option[String] = None): os.Path = {
    val manifest = new Manifest()
    manifest.getMainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
    automaticModuleName.foreach(manifest.getMainAttributes.putValue("Automatic-Module-Name", _))
    val file = dir / fileName
    val out = new JarOutputStream(os.write.outputStream(file), manifest)
    try out.putNextEntry(new ZipEntry("javassist/A.class"))
    finally out.close()
    file
  }

  private def moduleInfo(content: String): os.Path =
    os.temp(content, prefix = "module-info", suffix = ".java")

  /** The classes of a module that requires another one. */
  private def moduleDir(name: String, required: String, requiredJar: os.Path): os.Path = {
    val classes = os.temp.dir()
    val file = os.temp.dir() / "module-info.java"
    os.write(file, s"module $name { requires transitive $required; }")
    val javac = javax.tools.ToolProvider.getSystemJavaCompiler
    assertEquals(javac.run(null, null, null, "--module-path", requiredJar.toString, "-d", classes.toString, file.toString), 0)
    classes
  }

  private val javassist = jar("javassist-3.29.jar", Some("org.javassist"))
  private val oldJavassist = jar("javassist-3.12.jar")
  private val notAModule = jar("foo_3-1.0.jar")

  private def paths(options: Seq[String]): Seq[os.Path] =
    options.drop(1).flatMap(_.split(java.io.File.pathSeparator)).map(os.Path(_))

  test("required modules are found, comments are ignored") {
    val content = """/* requires a; */
                    |@Deprecated
                    |open module x.y { // requires b;
                    |  requires java.sql; requires static transitive c.d;
                    |  requires transitive
                    |    e_1;
                    |  exports requires.x;
                    |}""".stripMargin
    assertEquals(JavaModules.requiredModules(content), Seq("java.sql", "c.d", "e_1"))
  }

  test("only required modules are on the module path") {
    val classpath = Seq(oldJavassist, notAModule, javassist)
    val info = moduleInfo("module a { requires java.sql; requires static org.javassist; }")
    assertEquals(paths(JavaModules.modulePathOptions(classpath, Seq.empty, Seq(info))), Seq(javassist))

    val none = moduleInfo("module a { requires java.sql; }")
    assertEquals(JavaModules.modulePathOptions(classpath, Seq.empty, Seq(none)), Seq.empty)
    assertEquals(JavaModules.modulePathOptions(classpath, Seq("--module-path", "libs"), Seq(info)), Seq.empty)
  }

  test("modules required by other modules, and by --add-modules, are on the module path") {
    val lib = moduleDir("lib", "org.javassist", javassist)
    val classpath = Seq(oldJavassist, notAModule, lib, javassist)
    val info = moduleInfo("module a { requires lib; }")
    assertEquals(paths(JavaModules.modulePathOptions(classpath, Seq.empty, Seq(info))), Seq(lib, javassist))

    val none = moduleInfo("module a {}")
    assertEquals(paths(JavaModules.modulePathOptions(classpath, Seq("--add-modules", "org.javassist,x"), Seq(none))), Seq(javassist))
    assertEquals(
      paths(JavaModules.modulePathOptions(classpath, Seq("--add-modules=ALL-MODULE-PATH"), Seq(none))),
      Seq(oldJavassist, lib, javassist)
    )
  }

  test("the module's name is found") {
    assertEquals(JavaModules.moduleName("/* module a { */\n@Deprecated open module b.c {\n}"), Some("b.c"))
    assertEquals(JavaModules.moduleName("module d{}"), Some("d"))
  }
}
