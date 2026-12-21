package ba.sake.deder.publish

import java.io.File
import javax.tools.ToolProvider
import ba.sake.deder.{ClassLoaderUtils, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}

/** Runs Scaladoc (Scala 3 from `.tasty` files, Scala 2 from sources) or javadoc. Used by `javadocJar` and `docSite`. */
object DocGenerator {

  /** Files with one of `extensions` under `dirs`, skipping missing dirs. */
  def filesIn(dirs: Seq[os.Path], extensions: Set[String]): Seq[os.Path] =
    dirs.filter(os.exists).flatMap { dir =>
      os.walk(dir, skip = p => os.isFile(p) && !extensions.contains(p.ext)).filter(os.isFile)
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
      runMethod.invoke(scaladocClass.getConstructor().newInstance(), args)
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
      processMethod.invoke(scaladocClass.getConstructor().newInstance(), args)
    }

  /** javadoc for the `.java` sources. Returns the tool's output, for error messages. */
  def javadoc(sourceFiles: Seq[os.Path], classpath: Seq[os.Path], outDir: os.Path, extraArgs: Seq[String]): String = {
    val outStream = new java.io.ByteArrayOutputStream()
    val args = Array("-classpath", classpath.mkString(File.pathSeparator), "-d", outDir.toString) ++
      extraArgs ++ sourceFiles.filter(_.ext == "java").map(_.toString)
    ToolProvider.getSystemDocumentationTool.run(null, outStream, outStream, args*)
    outStream.toString
  }
}
