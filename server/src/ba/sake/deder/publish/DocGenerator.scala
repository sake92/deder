package ba.sake.deder.publish

import java.io.File
import java.lang.reflect.{InvocationTargetException, Method}
import javax.tools.ToolProvider
import ba.sake.deder.compilation.JavaModules
import ba.sake.deder.core.{ClassLoaderUtils, DederException, ErrorMessages, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}

/** Runs Scaladoc (Scala 3 from `.tasty` files, Scala 2 from sources) or javadoc. Used by `javadocJar` and `docSite`. */
object DocGenerator {

  /** Files with one of `extensions` under `dirs`, skipping missing dirs. Without `module-info.java`: the docs are made with
    * the classpath, which a Java module doesn't see.
    */
  def filesIn(dirs: Seq[os.Path], extensions: Set[String]): Seq[os.Path] =
    dirs.filter(os.exists).flatMap { dir =>
      os.walk(dir, skip = p => os.isFile(p) && !extensions.contains(p.ext)).filter(p => os.isFile(p) && !JavaModules.isModuleInfo(p))
    }

  /** Scala 3 Scaladoc, which reads the `.tasty` files (they include doc comments). */
  def scaladoc3(
      scalaVersion: String,
      tastyFiles: Seq[os.Path],
      classpath: Seq[os.Path],
      outDir: os.Path,
      extraArgs: Seq[String],
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger
  ): Unit = {
    val deps = Seq(Dependency.make(s"org.scala-lang::scaladoc:${scalaVersion}", scalaVersion))
    val scaladocJars = dependencyResolver.fetchFiles(deps, Some(notifications))
    ClassLoaderUtils.withClassLoader(scaladocJars, parent = null) { classLoader =>
      val scaladocClass = classLoader.loadClass("dotty.tools.scaladoc.Main")
      val runMethod = scaladocClass.getMethod("run", classOf[Array[String]])
      val args = Array("-d", outDir.toString, "-classpath", classpath.mkString(File.pathSeparator)) ++
        extraArgs ++ Seq("--") ++ tastyFiles.map(_.toString)
      val tool = s"Scaladoc ${scalaVersion}"
      val reporter = invokeTool(tool, runMethod, scaladocClass.getConstructor().newInstance(), args)
      // a dotty Reporter, from the Scaladoc's own class loader
      val hasErrors = reporter.getClass.getMethod("hasErrors").invoke(reporter).asInstanceOf[Boolean]
      if hasErrors then throw reportedErrors(tool)
    }
  }

  /** Scala 2 Scaladoc, run with the compiler JARs on the sources. */
  def scaladoc2(
      compilerJars: Seq[os.Path],
      sourceFiles: Seq[os.Path],
      classpath: Seq[os.Path],
      outDir: os.Path,
      extraArgs: Seq[String]
  ): Unit =
    ClassLoaderUtils.withClassLoader(compilerJars, parent = null) { classLoader =>
      val scaladocClass = classLoader.loadClass("scala.tools.nsc.ScalaDoc")
      val processMethod = scaladocClass.getMethod("process", classOf[Array[String]])
      val args = Array("-d", outDir.toString, "-classpath", classpath.mkString(File.pathSeparator)) ++
        extraArgs ++ Seq("--") ++ sourceFiles.map(_.toString)
      val ok = invokeTool("Scaladoc", processMethod, scaladocClass.getConstructor().newInstance(), args)
      if !ok.asInstanceOf[Boolean] then throw reportedErrors("Scaladoc")
    }

  /** The options of `scalacOptions` that suit Scaladoc 2, which type-checks the sources like scalac does: it needs the
    * same options and compiler plugins (macro annotations, kind-projector...). Fatal warnings are left out: Scaladoc
    * warns about its own things, such as links it cannot resolve.
    */
  def scaladoc2Options(scalacOptions: Seq[String], scalacPlugins: Seq[os.Path]): Seq[String] =
    scalacOptions.filterNot(Set("-Werror", "-Xfatal-warnings")) ++ scalacPlugins.map(p => s"-Xplugin:${p}")

  // Scaladoc prints its errors to the server's stderr, so they are in the server log, not in the exception
  private def reportedErrors(tool: String): DederException =
    DederException(s"${tool} reported errors, see them in .deder/logs/server.log")

  /** Calls the tool through reflection, reporting its own error instead of an `InvocationTargetException`. */
  private def invokeTool(tool: String, method: Method, instance: Object, args: Array[String]): Object =
    try method.invoke(instance, args)
    catch
      case e: InvocationTargetException =>
        val cause = Option(e.getCause).getOrElse(e)
        throw DederException(
          s"${tool} crashed with ${cause.getClass.getSimpleName}: ${ErrorMessages.describe(cause)}. " +
            "This is usually a bug in the tool itself, the stack trace is in .deder/logs/server.log",
          cause
        )

  /** javadoc for the `.java` sources. Doclint is off: Deder has no javadoc options to turn it off, and it would fail the
    * build on what are only style problems in doc comments, such as HTML that is not well-formed.
    */
  def javadoc(sourceFiles: Seq[os.Path], classpath: Seq[os.Path], outDir: os.Path, extraArgs: Seq[String]): Unit = {
    val outStream = new java.io.ByteArrayOutputStream()
    val args = Array("-classpath", classpath.mkString(File.pathSeparator), "-d", outDir.toString, "-Xdoclint:none") ++
      extraArgs ++ sourceFiles.filter(_.ext == "java").map(_.toString)
    val exitCode = ToolProvider.getSystemDocumentationTool.run(null, outStream, outStream, args*)
    if exitCode != 0 then throw DederException(s"javadoc failed with exit code ${exitCode}:\n${outStream.toString.trim}")
  }
}
