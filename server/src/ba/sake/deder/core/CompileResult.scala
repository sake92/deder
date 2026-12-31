package ba.sake.deder.core

import ba.sake.deder.plugin.Hashable

import ba.sake.tupson.JsonRW

case class CompileResult(
    classesDir: DederPath,
    errors: Int,
    warnings: Int,
    sourceCount: Int,
    diagnostics: List[FileDiagnostics] = Nil,
    // The producing compile task's own inputsHash. Used as the cache "output token" so downstream
    // tasks key on "compiled with inputs X" instead of re-hashing the (huge, non-deterministic)
    // class-file tree. Empty when unknown (e.g. BSP-synthesized failure results).
    inputsHash: String = "",
    // Whether dependent modules could start with the `early` result, see Pipelining
    pipelined: Boolean = false,
    // Only in the early result
    early: Option[EarlyOutput] = None
) derives JsonRW {
  def success: Boolean = errors == 0

  /** False when some errors are missing from `diagnostics` (those without a source position, e.g. a broken classpath),
    * so replaying this result from the cache would not tell the user what is wrong.
    */
  def hasAllErrors: Boolean =
    diagnostics.map(_.diagnostics.count(_.severity == CompileSeverity.Error)).sum >= errors
}

/** JAR with only the signatures (TASTy or pickles) of a module, written before its class files. */
case class EarlyOutput(jar: DederPath, scalaVersion: String) derives JsonRW

// One source file's diagnostics. A list (not a Map) because tupson cannot derive JsonRW
// for a Map with a non-String key (DederPath). Clean files are present with an empty list.
case class FileDiagnostics(file: DederPath, diagnostics: List[CompileDiagnostic]) derives JsonRW {

  /** Human-readable `file:line:col: message` lines (1-based line; ranges are stored 0-based). */
  def formatted(severity: CompileSeverity): List[String] =
    diagnostics.filter(_.severity == severity).map(d => s"${d.location(file)}: ${d.message}")
}

// `Compile*` prefix avoids clashing with bsp4j's Diagnostic/Range/DiagnosticSeverity, so the
// BSP layer can import both packages without qualification gymnastics.
case class CompileDiagnostic(
    range: CompileRange,
    severity: CompileSeverity,
    message: String,
    code: Option[String]
) derives JsonRW {

  /** `file:line:col`, with a 1-based line (ranges are stored 0-based); just `file` when there is no position. */
  def location(file: DederPath): String =
    if range.startLine >= 0 then s"${file.path}:${range.startLine + 1}:${range.startChar}" else s"${file.path}"
}

case class CompileRange(startLine: Int, startChar: Int, endLine: Int, endChar: Int) derives JsonRW

enum CompileSeverity derives JsonRW {
  case Error, Warning, Info, Hint
}

object CompileResult {
  // Output token: hash the PRODUCER'S inputsHash, not the class-file tree. The inputsHash already
  // captures every input to compile (sources, options, scalaVersion, compiler/dependency jars, and
  // — transitively — upstream modules' compile outputs), so for deterministic compilation it
  // uniquely identifies the output. This avoids content-hashing the (potentially huge, e.g. 14k
  // files) and non-deterministic classes dir on every cache-miss — the edit→compile hot path.
  // `classesDir` is deliberately NOT hashed; `diagnostics` is EXCLUDED (a BSP replay artifact, not
  // a build output — hashing it would churn jar/publish caches on a warning text change).
  given Hashable[CompileResult] with {
    def hash(value: CompileResult): String =
      // The early result must have the same hash as the final one, and the warnings aren't known yet.
      if value.pipelined then s"${value.inputsHash}-${value.errors}-${value.sourceCount}".hashStr
      else s"${value.inputsHash}-${value.errors}-${value.warnings}-${value.sourceCount}".hashStr
  }
}
