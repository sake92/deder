package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.DataClass

/** What [[TaskContext.compile]] compiles, and how. Only what is set here is used: the module's own compiler options,
  * plugins and classpath are not added.
  */
final class CompileRequest private (
    val scalaVersion: String,
    val sources: Seq[os.Path],
    val classpath: Seq[os.Path],
    val classesDir: os.Path,
    val scalacOptions: Seq[String],
    val scalacPlugins: Seq[os.Path],
    val javacOptions: Seq[String]
) extends DataClass {

  /** Scala compiler options, e.g. from [[CoreTasks.scalacOptions]]. None by default. */
  def withScalacOptions(scalacOptions: Seq[String]): CompileRequest = copy(scalacOptions = scalacOptions)

  /** Files of Scala compiler plugins, e.g. from [[CoreTasks.scalacPlugins]]. None by default. */
  def withScalacPlugins(scalacPlugins: Seq[os.Path]): CompileRequest = copy(scalacPlugins = scalacPlugins)

  /** Java compiler options. None by default. */
  def withJavacOptions(javacOptions: Seq[String]): CompileRequest = copy(javacOptions = javacOptions)

  private def copy(
      scalacOptions: Seq[String] = scalacOptions,
      scalacPlugins: Seq[os.Path] = scalacPlugins,
      javacOptions: Seq[String] = javacOptions
  ): CompileRequest =
    new CompileRequest(scalaVersion, sources, classpath, classesDir, scalacOptions, scalacPlugins, javacOptions)

  protected def fields: Product = (scalaVersion, sources, classpath, classesDir, scalacOptions, scalacPlugins, javacOptions)

  override def toString: String =
    s"CompileRequest(scalaVersion = $scalaVersion, sources = ${sources.size}, classesDir = $classesDir)"
}

object CompileRequest {

  /** @param scalaVersion
    *   version of the Scala compiler, e.g. from [[CoreTasks.scalaVersion]]
    * @param sources
    *   Scala and Java source files (not directories), inside the project root
    * @param classpath
    *   everything the sources need, including the Scala library, e.g. from [[CoreTasks.compileClasspath]]
    * @param classesDir
    *   where the class files go: a directory inside [[TaskContext.out]]. Deder deletes its previous contents.
    */
  def apply(
      scalaVersion: String,
      sources: Seq[os.Path],
      classpath: Seq[os.Path],
      classesDir: os.Path
  ): CompileRequest =
    new CompileRequest(scalaVersion, sources, classpath, classesDir, Seq.empty, Seq.empty, Seq.empty)
}

/** Result of a compilation: of the module, from [[CoreTasks.compile]], or of a plugin's own sources, from
  * [[TaskContext.compile]].
  *
  * [[CoreTasks.compile]] fails when there are errors, so tasks that depend on it only get successful results.
  */
final class CompileResult private (
    /** Directory with the class files. */
    val classesDir: os.Path,
    /** What the compilers reported. For [[CoreTasks.compile]] these are the ones Deder
      * keeps per source file: warnings of the Java compiler can be missing.
      */
    val diagnostics: Seq[CompileDiagnostic]
) extends DataClass {
  def errors: Seq[CompileDiagnostic] = diagnostics.filter(_.severity == CompileDiagnostic.Error)

  def warnings: Seq[CompileDiagnostic] = diagnostics.filter(_.severity == CompileDiagnostic.Warning)

  /** There are no errors, so the class files are complete. */
  def success: Boolean = errors.isEmpty

  protected def fields: Product = (classesDir, diagnostics)

  override def toString: String =
    s"CompileResult(classesDir = $classesDir, errors = ${errors.size}, warnings = ${warnings.size})"
}

object CompileResult {
  def apply(classesDir: os.Path, diagnostics: Seq[CompileDiagnostic]): CompileResult =
    new CompileResult(classesDir, diagnostics)
}

/** An error, warning or info message of a compiler. The position is empty when the compiler gave none. */
final class CompileDiagnostic private (
    /** [[CompileDiagnostic.Error]], [[CompileDiagnostic.Warning]] or [[CompileDiagnostic.Info]]. */
    val severity: String,
    val message: String,
    val file: Option[os.Path],
    /** Starts at 1. */
    val line: Option[Int],
    /** Starts at 1. */
    val column: Option[Int],
    /** Number of characters before the position in the file, starts at 0. Empty in results of [[CoreTasks.compile]]. */
    val offset: Option[Int]
) extends DataClass {
  def withFile(file: Option[os.Path]): CompileDiagnostic =
    new CompileDiagnostic(severity, message, file, line, column, offset)

  def withPosition(line: Option[Int], column: Option[Int], offset: Option[Int]): CompileDiagnostic =
    new CompileDiagnostic(severity, message, file, line, column, offset)

  protected def fields: Product = (severity, message, file, line, column, offset)

  /** `file:line:column: severity: message`, without the parts that are unknown. */
  override def toString: String = {
    val location = Seq(file, line, column).flatten.mkString(":")
    val prefix = if location.isEmpty then "" else s"$location: "
    s"$prefix$severity: $message"
  }
}

object CompileDiagnostic {
  val Error: String = "error"
  val Warning: String = "warning"
  val Info: String = "info"

  /** A diagnostic without a position. */
  def apply(severity: String, message: String): CompileDiagnostic =
    new CompileDiagnostic(severity, message, None, None, None, None)
}
