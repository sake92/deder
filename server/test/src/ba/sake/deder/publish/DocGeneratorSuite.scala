package ba.sake.deder.publish

import ba.sake.deder.core.{CacheStatsRegistry, ClassLoaderUtils, DederException, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolver}

/** The doc tools fail the task when they report errors, such as an API type that is not on the classpath. */
class DocGeneratorSuite extends munit.FunSuite {

  private val resolver = DependencyResolver(Seq.empty, CacheStatsRegistry())
  private val notifications = ServerNotificationsLogger(_ => ())

  private def fetch(dep: String, scalaVersion: String): Seq[os.Path] =
    resolver.fetchFiles(Seq(Dependency.make(dep, scalaVersion)))

  private lazy val commonsLang = fetch("org.apache.commons:commons-lang3:3.17.0", "3.7.1")

  private def writeJava(dir: os.Path): os.Path = {
    val file = dir / "src/demo/Lib.java"
    os.write(
      file,
      """package demo;
        |/** Uses a type of commons-lang3 in its API. */
        |public class Lib {
        |  public static org.apache.commons.lang3.tuple.Pair<String, String> pair() { return null; }
        |}
        |""".stripMargin,
      createFolders = true
    )
    file
  }

  private def writeScala(dir: os.Path): os.Path = {
    val file = dir / "src/demo/Lib.scala"
    os.write(
      file,
      """package demo
        |/** Uses a type of commons-lang3 in its API. */
        |object Lib {
        |  def pair: org.apache.commons.lang3.tuple.Pair[String, String] = null
        |}
        |""".stripMargin,
      createFolders = true
    )
    file
  }

  test("javadoc documents the API when its types are on the classpath") {
    val dir = os.temp.dir()
    DocGenerator.javadoc(Seq(writeJava(dir)), commonsLang, dir / "out", extraArgs = Seq.empty)
    assert(os.exists(dir / "out/demo/Lib.html"))
  }

  test("javadoc fails with its errors when an API type is missing") {
    val dir = os.temp.dir()
    val e = intercept[DederException] {
      DocGenerator.javadoc(Seq(writeJava(dir)), Seq.empty, dir / "out", extraArgs = Seq.empty)
    }
    assert(e.getMessage.contains("javadoc failed"), e.getMessage)
    assert(e.getMessage.contains("org.apache.commons.lang3.tuple"), e.getMessage)
  }

  test("Scaladoc 2 fails when an API type is missing") {
    val dir = os.temp.dir()
    val compilerJars = fetch("org.scala-lang:scala-compiler:2.13.16", "2.13.16")
    val scalaLibrary = compilerJars.filter(_.last.startsWith("scala-library-"))
    val source = writeScala(dir)
    os.makeDir.all(dir / "ok")
    DocGenerator.scaladoc2(compilerJars, Seq(source), scalaLibrary ++ commonsLang, dir / "ok", extraArgs = Seq.empty)
    assert(os.exists(dir / "ok/index.html"))
    os.makeDir.all(dir / "missing")
    val e = intercept[DederException] {
      DocGenerator.scaladoc2(compilerJars, Seq(source), scalaLibrary, dir / "missing", extraArgs = Seq.empty)
    }
    assert(e.getMessage.contains("Scaladoc reported errors"), e.getMessage)
  }

  // Scaladoc 3 reads .tasty files and tolerates a missing API type, so here the error is a missing output dir
  test("Scaladoc 3 fails when it reports errors") {
    val dir = os.temp.dir()
    val scalaVersion = "3.7.1"
    // compile with commons-lang3, then document without it
    val classesDir = dir / "classes"
    os.makeDir.all(classesDir)
    val scalaLibrary = fetch(s"org.scala-lang::scala3-library:${scalaVersion}", scalaVersion)
    ClassLoaderUtils.withClassLoader(fetch(s"org.scala-lang::scala3-compiler:${scalaVersion}", scalaVersion), null) {
      classLoader =>
        val mainClass = classLoader.loadClass("dotty.tools.dotc.Main")
        val reporter = mainClass
          .getMethod("process", classOf[Array[String]])
          .invoke(
            null,
            Array("-d", classesDir.toString, "-classpath", (scalaLibrary ++ commonsLang).mkString(java.io.File.pathSeparator)) ++
              Array(writeScala(dir).toString)
          )
        assert(!reporter.getClass.getMethod("hasErrors").invoke(reporter).asInstanceOf[Boolean], "compile failed")
    }
    val tastyFiles = DocGenerator.filesIn(Seq(classesDir), Set("tasty"))
    assert(tastyFiles.nonEmpty)
    os.makeDir.all(dir / "ok")
    DocGenerator.scaladoc3(scalaVersion, tastyFiles, scalaLibrary ++ commonsLang, dir / "ok", Seq.empty, resolver, notifications)
    assert(os.exists(dir / "ok/index.html"))
    val e = intercept[DederException] {
      DocGenerator.scaladoc3(scalaVersion, tastyFiles, scalaLibrary, dir / "missing", Seq.empty, resolver, notifications)
    }
    assert(e.getMessage.contains(s"Scaladoc ${scalaVersion} reported errors"), e.getMessage)
  }
}
