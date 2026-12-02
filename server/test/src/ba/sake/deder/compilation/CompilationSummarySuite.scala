package ba.sake.deder.compilation

import java.time.Duration
import ba.sake.deder.{CompileResult, DederPath, ModuleFailure, PlainTextWritable, Summarizable}

class CompilationSummarySuite extends munit.FunSuite {

  private def render(results: Seq[(String, CompileResult)], failures: Seq[ModuleFailure]): String =
    summon[PlainTextWritable[CompilationSummary]].write(
      summon[Summarizable[CompileResult, CompilationSummary]].summarize(results, failures, Duration.ofSeconds(1))
    )

  test("distinguishes compile errors, own failures and skipped dependents") {
    val out = render(
      Seq("common" -> CompileResult(DederPath(os.SubPath("c")), errors = 2, warnings = 1, sourceCount = 3)),
      Seq(
        ModuleFailure("app", "Error downloading org.scala-lang:scala3-compiler_3:3.99.0\n  not found: ...", None),
        ModuleFailure("frontend", "result was unsuccessful", Some("common"))
      )
    )
    assert(out.contains("🔴 FAILED common (2 errors, 1 warnings)"), out)
    assert(out.contains("🔴 FAILED app (Error downloading org.scala-lang:scala3-compiler_3:3.99.0)"), out)
    assert(out.contains("⏭️  SKIPPED frontend (common failed)"), out)
  }

  test("summary with failures only (no compile results) still renders") {
    val out = render(Seq.empty, Seq(ModuleFailure("app", "boom", None)))
    assert(out.contains("🔴 COMPILE FAILED  1 module"), out)
    assert(out.contains("🔴 FAILED app (boom)"), out)
  }
}
