package ba.sake.deder.pluginhost

import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import scala.util.Using
import ba.sake.deder.core.CacheStatsRegistry
import ba.sake.deder.deps.DependencyResolver

/** A plugin that depends on Twirl 2.x, which needs scala-parser-combinators 2.x, while the server bundles 1.1.2. */
class PluginClassLoaderSuite extends munit.FunSuite {

  private val twirlCompiler = "org.playframework.twirl::twirl-compiler:2.0.9"
  private val parsersClass = "scala.util.parsing.combinator.Parsers"

  private lazy val pluginJars: Seq[os.Path] =
    DependencyResolver(Seq.empty, CacheStatsRegistry()).fetchFiles(pluginDependencies(Seq(twirlCompiler), "3.9.0"))

  private def pluginLoader(): URLClassLoader =
    PluginClassLoader(pluginJars.map(_.toIO.toURI.toURL).toArray, PluginParentClassLoader.create())

  private def jarOf(cls: Class[?]): String = cls.getProtectionDomain.getCodeSource.getLocation.getPath

  test("plugin resolution leaves out the modules the plugin shares with the server, and keeps the rest") {
    val names = pluginJars.map(_.last)
    for shared <- Seq("scala-library-", "scala3-library_3-", "os-lib_3-", "geny_3-", "pkl-core-") do
      assert(!names.exists(_.startsWith(shared)), s"$shared in $names")
    assert(names.exists(_.startsWith("twirl-compiler_3-")), names)
    assert(names.exists(_.startsWith("scala-parser-combinators_3-2.")), names)
  }

  test("a plugin gets its own version of a library the server also bundles, and the server's standard library") {
    Using.resource(pluginLoader()) { loader =>
      assert(jarOf(loader.loadClass(parsersClass)).contains("scala-parser-combinators_3-2."))
      assertEquals(loader.loadClass("scala.Option"), classOf[Option[?]])
      assertEquals(loader.loadClass("os.Path"), classOf[os.Path])
      assertEquals(
        loader.loadClass("ba.sake.deder.plugin.DederPlugin"),
        classOf[ba.sake.deder.plugin.DederPlugin]
      )
    }
  }

  test("a plugin can run the Twirl 2.x compiler directly") {
    val dir = os.temp.dir()
    os.write(dir / "views" / "hello.scala.html", "@(name: String)\n<h1>Hello @name!</h1>\n", createFolders = true)
    Using.resource(pluginLoader()) { loader =>
      compileTwirl(loader, dir / "views" / "hello.scala.html", dir / "views", dir / "out")
    }
    val generated = os.walk(dir / "out").filter(_.last.endsWith(".template.scala"))
    assert(generated.nonEmpty)
    assert(os.read(generated.head).contains("Hello"))
  }

  /** Calls `play.twirl.compiler.TwirlCompiler.compile` through reflection: its parameters are Scala types of the plugin's
    * classloader, which this test cannot name statically.
    */
  private def compileTwirl(loader: ClassLoader, source: os.Path, sourceDir: os.Path, out: os.Path): Unit = {
    def module(name: String): (Class[?], AnyRef) = {
      val cls = Class.forName(name + "$", true, loader)
      cls -> cls.getField("MODULE$").get(null)
    }
    val (compilerClass, compiler) = module("play.twirl.compiler.TwirlCompiler")
    val (_, codec) = module("scala.io.Codec")
    val compile = compilerClass.getMethods.find(m => m.getName == "compile" && m.getParameterCount == 9).get
    val imports = compilerClass.getMethod("defaultImports", classOf[String]).invoke(compiler, "3.9.0")
    try
      compile.invoke(
        compiler,
        source.toIO,
        sourceDir.toIO,
        out.toIO,
        "play.twirl.api.HtmlFormat",
        Some("3.9.0"),
        imports,
        Seq.empty[String],
        codec.getClass.getMethod("UTF8").invoke(codec),
        java.lang.Boolean.FALSE
      )
    catch case e: InvocationTargetException => throw e.getCause
  }
}
