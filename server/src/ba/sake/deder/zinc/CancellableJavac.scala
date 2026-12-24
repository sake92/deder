package ba.sake.deder.zinc

import java.io.{InputStream, OutputStream, Writer}
import java.lang.Iterable as JIterable
import java.nio.charset.Charset
import java.util.{Locale, Set as JSet}
import javax.lang.model.SourceVersion
import javax.tools.*
import com.sun.source.util.{JavacTask, TaskEvent, TaskListener}

/** The JDK's in-process javac, stopping when `checkCancelled` throws. Javac has no cancellation of its own and ignores
  * thread interrupts, so without this a cancelled compile continues until all sources are compiled.
  *
  * `checkCancelled` is called on the compiling thread, before and after each step (parse, analyze, generate...) of each
  * source file or class. Javac wraps what it throws in a RuntimeException.
  */
class CancellableJavac(underlying: JavaCompiler, checkCancelled: () => Unit) extends JavaCompiler {

  override def getTask(
      out: Writer,
      fileManager: JavaFileManager,
      diagnosticListener: DiagnosticListener[? >: JavaFileObject],
      options: JIterable[String],
      classes: JIterable[String],
      compilationUnits: JIterable[? <: JavaFileObject]
  ): JavaCompiler.CompilationTask = {
    val task = underlying.getTask(out, fileManager, diagnosticListener, options, classes, compilationUnits)
    task match {
      case javacTask: JavacTask =>
        javacTask.addTaskListener(new TaskListener {
          override def started(e: TaskEvent): Unit = checkCancelled()
          override def finished(e: TaskEvent): Unit = checkCancelled()
        })
      case _ =>
    }
    task
  }

  override def getStandardFileManager(
      diagnosticListener: DiagnosticListener[? >: JavaFileObject],
      locale: Locale,
      charset: Charset
  ): StandardJavaFileManager = underlying.getStandardFileManager(diagnosticListener, locale, charset)

  override def isSupportedOption(option: String): Int = underlying.isSupportedOption(option)

  override def run(in: InputStream, out: OutputStream, err: OutputStream, arguments: String*): Int =
    underlying.run(in, out, err, arguments*)

  override def getSourceVersions: JSet[SourceVersion] = underlying.getSourceVersions

  override def name(): String = underlying.name()
}
