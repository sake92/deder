package ba.sake.deder.compilation

import java.time.Duration
import ba.sake.deder.core.{CompileResult, DederPath, ModuleFailure, PlainTextWritable, Summarizable}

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
    assert(out.contains("│  Failed: 2  │  Errors: 2  │  Warnings: 1  │  1.00s"), out)
    assert(out.contains("🔴 FAILED common (2 errors, 1 warning)"), out)
    assert(out.contains("🔴 FAILED app (Error downloading org.scala-lang:scala3-compiler_3:3.99.0)"), out)
    assert(out.contains("⏭️  SKIPPED frontend (common failed)"), out)
  }

  test("summary with failures only (no compile results) still renders") {
    val out = render(Seq.empty, Seq(ModuleFailure("app", "boom", None)))
    assert(out.contains("🔴 COMPILE FAILED  1 module"), out)
    assert(out.contains("🔴 FAILED app (boom)"), out)
  }

  test("counts modules that failed without compile errors") {
    val out = render(
      Seq("ok" -> CompileResult(DederPath(os.SubPath("c")), errors = 0, warnings = 0, sourceCount = 1)),
      Seq(
        ModuleFailure("a", "NoSuchFileException: /cache/x.pom", None),
        ModuleFailure("b", "NoSuchFileException: /cache/x.pom", None),
        ModuleFailure("a-test", "a failed", Some("a"))
      )
    )
    assert(out.contains("🔴 COMPILE FAILED  4 modules  │  Failed: 2  │  1.00s"), out)
    assert(out.contains("🔴 FAILED a (NoSuchFileException: /cache/x.pom)"), out)
  }

  test("counts that are zero are left out") {
    val out = render(Seq("ok" -> CompileResult(DederPath(os.SubPath("c")), 0, 0, 1)), Seq.empty)
    assert(out.contains("✅ COMPILED  1 module  │  1.00s"), out)
  }

  test("a cancelled compile is reported as cancelled, with its dependents skipped") {
    val out = render(
      Seq.empty,
      Seq(
        ModuleFailure("server", "Task 'compile' on module 'server' was cancelled", None, cancelled = true),
        ModuleFailure("server-test", "Task 'compile' on module 'server' was cancelled", Some("server"), cancelled = true)
      )
    )
    assert(out.contains("🚫 COMPILE CANCELLED  2 modules"), out)
    assert(out.contains("  🚫 CANCELLED server\n"), out)
    assert(out.contains("⏭️  SKIPPED server-test (server was cancelled)"), out)
    assert(!out.contains("FAILED"), out)
  }
}
