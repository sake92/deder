package ba.sake.deder.zinc

import java.io.File
import java.nio.file.Path
import scala.sys.process.Process
import sbt.internal.inc.CompilerArguments
import sbt.internal.inc.javac.{ForkedJava, JavacLogger}
import sbt.util.Logger.xlog2Log
import xsbti.{PathBasedFile, VirtualFile}
import xsbti.compile.{IncToolOptions, JavaCompiler, Output}

/** Runs the javac of `javaHome` as a separate process, and kills it when `isCancelled` or when the compiling thread is
  * interrupted. Zinc's own `ForkedJavaCompiler` leaves the process running, so a cancelled javac would keep writing
  * class files, also while the next compile runs. Otherwise this does the same as `ForkedJava.launch`.
  */
class CancellableForkedJavac(javaHome: Option[Path], isCancelled: () => Boolean) extends JavaCompiler {

  private val PollIntervalMillis = 50

  private val javacExecutable =
    javaHome.fold("javac")(_.resolve("bin").resolve("javac").toAbsolutePath.toString)

  override def run(
      sources: Array[VirtualFile],
      options: Array[String],
      output: Output,
      incToolOptions: IncToolOptions,
      reporter: xsbti.Reporter,
      log: xsbti.Logger
  ): Boolean = {
    // options for the JVM of javac are not allowed in the arguments file
    val (jvmOptions, javacOptions) = options.toSeq.partition(_.startsWith("-J"))
    val sourcePaths = sources.toSeq.map { case f: PathBasedFile => f.toPath.toAbsolutePath.toString }
    val arguments = javacOptions ++ CompilerArguments.outputOption(output) ++ sourcePaths
    ForkedJava.withArgumentFile(arguments) { argumentsFile =>
      val argumentsFileOption = s"@${argumentsFile.getAbsolutePath.replace('\\', '/')}"
      val command = Seq(javacExecutable) ++ jvmOptions ++ Seq(argumentsFileOption)
      val workDir = new File(".").getCanonicalFile
      val javacLogger = new JavacLogger(xlog2Log(log), reporter, workDir)
      var exitCode = -1
      try {
        val process = Process(command, workDir).run(javacLogger)
        try {
          while process.isAlive() && !isCancelled() do Thread.sleep(PollIntervalMillis)
        } finally if process.isAlive() then process.destroy()
        exitCode = process.exitValue()
      } finally javacLogger.flush("javac", exitCode)
      exitCode == 0
    }
  }

  override def supportsDirectToJar(): Boolean = false
}
