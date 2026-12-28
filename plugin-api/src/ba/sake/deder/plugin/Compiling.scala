package ba.sake.deder.plugin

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
) {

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

  private def fields = (scalaVersion, sources, classpath, classesDir, scalacOptions, scalacPlugins, javacOptions)

  override def equals(other: Any): Boolean = other match {
    case that: CompileRequest => fields == that.fields
    case _                    => false
  }

  override def hashCode(): Int = fields.##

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

/** Result of [[TaskContext.compile]]. */
final class CompileResult private (
    /** Everything the compilers reported. */
    val diagnostics: Seq[CompileDiagnostic]
) {
  def errors: Seq[CompileDiagnostic] = diagnostics.filter(_.severity == CompileDiagnostic.Error)

  def warnings: Seq[CompileDiagnostic] = diagnostics.filter(_.severity == CompileDiagnostic.Warning)

  /** There are no errors, so the class files are complete. */
  def success: Boolean = errors.isEmpty

  override def equals(other: Any): Boolean = other match {
    case that: CompileResult => diagnostics == that.diagnostics
    case _                   => false
  }

  override def hashCode(): Int = diagnostics.##

  override def toString: String = s"CompileResult(errors = ${errors.size}, warnings = ${warnings.size})"
}

object CompileResult {
  def apply(diagnostics: Seq[CompileDiagnostic]): CompileResult = new CompileResult(diagnostics)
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
    /** Number of characters before the position in the file, starts at 0. */
    val offset: Option[Int]
) {
  def withFile(file: Option[os.Path]): CompileDiagnostic =
    new CompileDiagnostic(severity, message, file, line, column, offset)

  def withPosition(line: Option[Int], column: Option[Int], offset: Option[Int]): CompileDiagnostic =
    new CompileDiagnostic(severity, message, file, line, column, offset)

  private def fields = (severity, message, file, line, column, offset)

  override def equals(other: Any): Boolean = other match {
    case that: CompileDiagnostic => fields == that.fields
    case _                       => false
  }

  override def hashCode(): Int = fields.##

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
