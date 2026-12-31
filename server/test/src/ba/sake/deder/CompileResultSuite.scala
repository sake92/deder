package ba.sake.deder

import ba.sake.deder.core.*
import ba.sake.deder.plugin.Hashable

class CompileResultSuite extends munit.FunSuite {

  test("hash keys on inputsHash, NOT classesDir content (no per-build class-tree hashing)") {
    val a = CompileResult(DederPath("mod-a/classes"), errors = 0, warnings = 0, sourceCount = 3, inputsHash = "H1")
    // Same inputsHash, DIFFERENT classesDir path: must hash identically (classesDir is not hashed).
    val b = a.copy(classesDir = DederPath("totally/different/dir"))
    assertEquals(Hashable[CompileResult].hash(a), Hashable[CompileResult].hash(b))
  }

  test("hash changes when inputsHash changes (downstream invalidates on real input change)") {
    val a = CompileResult(DederPath("mod-a/classes"), errors = 0, warnings = 0, sourceCount = 3, inputsHash = "H1")
    val b = a.copy(inputsHash = "H2")
    assertNotEquals(Hashable[CompileResult].hash(a), Hashable[CompileResult].hash(b))
  }

  test("hash distinguishes success from failure for the same inputs (BSP/downstream see the flip)") {
    val ok = CompileResult(DederPath("mod-a/classes"), errors = 0, warnings = 0, sourceCount = 3, inputsHash = "H1")
    val failed = ok.copy(errors = 1)
    assertNotEquals(Hashable[CompileResult].hash(ok), Hashable[CompileResult].hash(failed))
  }

  test("hash ignores diagnostics (warning-text churn must not invalidate downstream)") {
    val base = CompileResult(DederPath("mod-a/classes"), errors = 0, warnings = 1, sourceCount = 3, inputsHash = "H1")
    val withDiag = base.copy(diagnostics =
      List(FileDiagnostics(DederPath("mod-a/src/X.scala"), Nil))
    )
    assertEquals(Hashable[CompileResult].hash(base), Hashable[CompileResult].hash(withDiag))
  }

  test("the early result of a pipelined compile has the same hash as the final one, which has warnings") {
    val early = CompileResult(
      DederPath("mod-a/classes"),
      errors = 0,
      warnings = 0,
      sourceCount = 3,
      inputsHash = "H1",
      pipelined = true,
      early = Some(EarlyOutput(DederPath("mod-a/early.jar"), "3.9.0"))
    )
    val done = early.copy(warnings = 2, early = None)
    assertEquals(Hashable[CompileResult].hash(early), Hashable[CompileResult].hash(done))
  }

  test("hasAllErrors is false when an error has no source position to be listed under") {
    val file = DederPath("mod-a/src/X.scala")
    def diagnostic(severity: CompileSeverity) = CompileDiagnostic(CompileRange(0, 0, 0, 1), severity, "msg", None)
    val result = CompileResult(
      DederPath("mod-a/classes"),
      errors = 1,
      warnings = 1,
      sourceCount = 1,
      diagnostics = List(FileDiagnostics(file, List(diagnostic(CompileSeverity.Warning))))
    )
    assert(!result.hasAllErrors)
    val listed = List(FileDiagnostics(file, List(diagnostic(CompileSeverity.Error))))
    assert(result.copy(diagnostics = listed).hasAllErrors)
    assert(result.copy(errors = 0, diagnostics = Nil).hasAllErrors)
  }
}
