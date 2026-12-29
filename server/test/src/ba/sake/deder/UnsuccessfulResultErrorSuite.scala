package ba.sake.deder

import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.testing.DederTestResults

class UnsuccessfulResultErrorSuite extends munit.FunSuite {

  private def diag(line: Int, col: Int, msg: String, severity: CompileSeverity = CompileSeverity.Error) =
    CompileDiagnostic(CompileRange(line, col, line, col), severity, msg, None)

  test("compile failure lists errors with 1-based lines, skipping warnings") {
    val result = CompileResult(
      classesDir = DederPath("out/classes"),
      errors = 2,
      warnings = 1,
      sourceCount = 1,
      diagnostics = List(
        FileDiagnostics(
          DederPath("app/src/Main.scala"),
          List(diag(0, 7, "not found: foo"), diag(4, 2, "unused", CompileSeverity.Warning), diag(9, 0, "type mismatch"))
        )
      )
    )
    assertEquals(
      TaskExecResult.unsuccessfulResultError(result),
      """compilation failed with 2 errors:
        |  app/src/Main.scala:1:7: not found: foo
        |  app/src/Main.scala:10:0: type mismatch""".stripMargin
    )
  }

  test("compile errors are plain text, multi-line messages indented") {
    val result = CompileResult(
      DederPath("out/classes"),
      errors = 1,
      warnings = 0,
      sourceCount = 1,
      diagnostics = List(
        FileDiagnostics(DederPath("A.scala"), List(diag(15, 15, "Found:    (\u001b[32m\"nope\"\u001b[0m : String)\nRequired: Int")))
      )
    )
    assertEquals(
      TaskExecResult.unsuccessfulResultError(result),
      """compilation failed with 1 error:
        |  A.scala:16:15: Found:    ("nope" : String)
        |    Required: Int""".stripMargin
    )
  }

  test("long lists are truncated") {
    val result = CompileResult(
      DederPath("out/classes"),
      errors = 12,
      warnings = 0,
      sourceCount = 1,
      diagnostics = List(FileDiagnostics(DederPath("A.scala"), List.tabulate(12)(i => diag(i, 0, s"e$i"))))
    )
    val msg = TaskExecResult.unsuccessfulResultError(result)
    assert(msg.contains("A.scala:10:0: e9"), msg)
    assert(!msg.contains("e10"), msg)
    assert(msg.endsWith("  ... and 2 more"), msg)
  }

  test("compile failure without diagnostics still gives the count") {
    val result = CompileResult(DederPath("out/classes"), errors = 1, warnings = 0, sourceCount = 1)
    assertEquals(TaskExecResult.unsuccessfulResultError(result), "compilation failed with 1 error")
  }

  test("test failure lists failed test names") {
    val result = DederTestResults(
      total = 5,
      passed = 3,
      failed = 1,
      errors = 1,
      skipped = 0,
      duration = 10,
      failedTestNames = Seq("a.Suite1.t1", "a.Suite2.t2")
    )
    assertEquals(
      TaskExecResult.unsuccessfulResultError(result),
      """tests failed (1 failed, 1 errored of 5):
        |  a.Suite1.t1
        |  a.Suite2.t2""".stripMargin
    )
  }

  test("unknown result types fall back to the generic message") {
    assertEquals(TaskExecResult.unsuccessfulResultError("x"), TaskExecResult.UnsuccessfulResultError)
  }
}
