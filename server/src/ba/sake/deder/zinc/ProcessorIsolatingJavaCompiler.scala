package ba.sake.deder.zinc

import java.io.{InputStream, OutputStream, Writer}
import java.lang.Iterable as JIterable
import java.net.URLClassLoader
import java.nio.charset.Charset
import java.util.{Locale, Set as JSet}
import javax.lang.model.SourceVersion
import javax.tools.{
  DiagnosticListener,
  ForwardingJavaFileManager,
  JavaCompiler,
  JavaFileManager,
  JavaFileObject,
  StandardJavaFileManager
}

/** The JDK's in-process javac, except that annotation processors and javac plugins don't see the server's classes.
  *
  * Javac loads them in a classloader whose parent is the loader of javac itself. That is the app classloader, which also
  * has the server JAR, so the server's libraries would win over those of the processor: e.g. ErrorProne crashed on the
  * server's older Guava.
  */
private[zinc] final class ProcessorIsolatingJavaCompiler(underlying: JavaCompiler) extends JavaCompiler {
  import ProcessorIsolatingJavaCompiler.*

  override def getTask(
      out: Writer,
      fileManager: JavaFileManager,
      diagnosticListener: DiagnosticListener[? >: JavaFileObject],
      options: JIterable[String],
      classes: JIterable[String],
      compilationUnits: JIterable[? <: JavaFileObject]
  ): JavaCompiler.CompilationTask = {
    val isolatingFileManager = IsolatingFileManager(fileManager)
    underlying.getTask(out, isolatingFileManager, diagnosticListener, options, classes, compilationUnits)
  }

  override def getStandardFileManager(
      diagnosticListener: DiagnosticListener[? >: JavaFileObject],
      locale: Locale,
      charset: Charset
  ): StandardJavaFileManager =
    underlying.getStandardFileManager(diagnosticListener, locale, charset)

  override def name(): String = underlying.name()

  override def isSupportedOption(option: String): Int = underlying.isSupportedOption(option)

  override def getSourceVersions: JSet[SourceVersion] = underlying.getSourceVersions

  override def run(in: InputStream, out: OutputStream, err: OutputStream, arguments: String*): Int =
    underlying.run(in, out, err, arguments*)
}

private[zinc] object ProcessorIsolatingJavaCompiler {

  // Processors must use the same javac classes as the javac that runs them.
  // Not all of `com.sun.`: the server JAR has com.sun.jna.
  private val SharedPrefixes = Seq("com.sun.source.", "com.sun.tools.")

  /** Only the JDK and javac's own classes, nothing from the server JAR. */
  private object JdkClassLoader extends ClassLoader(ClassLoader.getPlatformClassLoader) {
    override def findClass(name: String): Class[?] =
      if SharedPrefixes.exists(name.startsWith) then ClassLoader.getSystemClassLoader.loadClass(name)
      else throw ClassNotFoundException(name)
  }

  private final class IsolatingFileManager(underlying: JavaFileManager)
      extends ForwardingJavaFileManager[JavaFileManager](underlying) {

    // For every location: without a -processorpath, javac looks for processors on the classpath.
    // Javac closes the returned classloader.
    override def getClassLoader(location: JavaFileManager.Location): ClassLoader =
      super.getClassLoader(location) match {
        case original: URLClassLoader =>
          val urls = original.getURLs
          original.close()
          URLClassLoader(urls, JdkClassLoader)
        case other => other
      }
  }
}
