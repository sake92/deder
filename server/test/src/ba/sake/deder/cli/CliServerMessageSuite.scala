package ba.sake.deder.cli

import ba.sake.tupson.*
import CliServerMessage.*
import ba.sake.deder.core.{LogLevel, OutputFormat, RequestContext}
import ox.*

class CliServerMessageSuite extends munit.FunSuite {

  test("CliServerMessage should be serializable to JSON") {
    locally {
      val msg = Output("This is some output")
      val json = msg.toJson()
      val parsed = json.parseJson[CliServerMessage]
      assertEquals(parsed, msg)
    }
    locally {
      val msg = Log("This is a log message", LogLevel.INFO)
      val json = msg.toJson()
      val parsed = json.parseJson[CliServerMessage]
      assertEquals(parsed, msg)
    }
    locally {
      val msg = RunSubprocess(Seq("echo", "Hello, World!"), Map.empty, watch = false)
      val json = msg.toJson()
      val parsed = json.parseJson[CliServerMessage]
      assertEquals(parsed, msg)
    }
    locally {
      val msg = Exit(0, serverShuttingDown = true)
      val json = msg.toJson()
      val parsed = json.parseJson[CliServerMessage]
      assertEquals(parsed, msg)
    }
  }

  test("log() wraps message body in ANSI color by severity") {
    val ctx = RequestContext(logLevel = LogLevel.INFO)
    RequestContext.current.supervisedWhere(ctx) {
      val errMsg = CliServerMessage.log("build failed", LogLevel.ERROR)
      assertContains(errMsg.text, fansi.Color.Red("build failed").toString())

      val warnMsg = CliServerMessage.log("deprecated", LogLevel.WARNING)
      assertContains(warnMsg.text, fansi.Color.Yellow("deprecated").toString())

      val infoMsg = CliServerMessage.log("all good", LogLevel.INFO)
      assertEquals(infoMsg.text, "all good")
    }
  }

  test("log() prefixes level label only when logLevel >= DEBUG") {
    val infoCtx = RequestContext(logLevel = LogLevel.INFO)
    RequestContext.current.supervisedWhere(infoCtx) {
      val msg = CliServerMessage.log("hello", LogLevel.ERROR)
      // In INFO mode, no prefix — just the colored message body
      assertEquals(msg.text, fansi.Color.Red("hello").toString())
    }
    val debugCtx = RequestContext(logLevel = LogLevel.DEBUG)
    RequestContext.current.supervisedWhere(debugCtx) {
      val msg = CliServerMessage.log("hello", LogLevel.ERROR)
      // In DEBUG mode, prefix label "error" appears (colored with fansi)
      assertContains(msg.text, "error")
      // The opening bracket '[' is present (it's plain, outside ANSI wraps)
      assertContains(msg.text, "[")
    }
  }

  test("log() colors module ID but not brackets, same module gets same color") {
    val ctx = RequestContext(logLevel = LogLevel.INFO)
    RequestContext.current.supervisedWhere(ctx) {
      val msg1 = CliServerMessage.log("hello1", LogLevel.INFO, Some("myapp"))
      val msg2 = CliServerMessage.log("hello2", LogLevel.INFO, Some("myapp"))

      // Same module should get same color (deterministic from hash)
      val color1 = extractAnsiWrap(msg1.text, "myapp")
      val color2 = extractAnsiWrap(msg2.text, "myapp")
      assertEquals(color1, color2, "same module should get same color across calls")

      // Different module may get different color
      val msg3 = CliServerMessage.log("hello3", LogLevel.INFO, Some("other"))
      assertContains(msg3.text, "other")
    }
  }

  private def extractAnsiWrap(text: String, substr: String): String = {
    val idx = text.indexOf(substr)
    if (idx < 0) return ""
    val before = text.substring(0, idx)
    val escStart = before.lastIndexOf("\u001b[")
    if (escStart < 0) ""
    else before.substring(escStart)
  }

  private def assertContains(haystack: String, needle: String)(implicit loc: munit.Location): Unit = {
    assert(haystack.contains(needle), s"Expected '$haystack' to contain '$needle'")
  }

  test("log() produces plain text (no ANSI escapes) when noColor is true") {
    val ctx = RequestContext(noColor = true)
    RequestContext.current.supervisedWhere(ctx) {
      val errMsg = CliServerMessage.log("build failed", LogLevel.ERROR)
      assert(!errMsg.text.contains("\u001b["), "should not contain ANSI escapes")
      assertContains(errMsg.text, "build failed")

      val warnMsg = CliServerMessage.log("deprecated", LogLevel.WARNING)
      assert(!warnMsg.text.contains("\u001b["), "should not contain ANSI escapes")
      assertContains(warnMsg.text, "deprecated")

      val infoMsg = CliServerMessage.log("all good", LogLevel.INFO)
      assertEquals(infoMsg.text, "all good")
    }
  }

  test("log() strips pre-existing ANSI codes from text when noColor is true") {
    val ctx = RequestContext(noColor = true)
    RequestContext.current.supervisedWhere(ctx) {
      // Simulate text that has pre-existing ANSI (like from DederTestRunner)
      val coloredText = fansi.Color.Red("FAILED").toString()
      val msg = CliServerMessage.log(coloredText, LogLevel.ERROR)
      assert(!msg.text.contains("\u001b["), "should strip pre-existing ANSI")
      assertContains(msg.text, "FAILED")
    }
  }

  test("log() keeps existing colored behavior when noColor is false (default)") {
    val ctx = RequestContext(noColor = false, logLevel = LogLevel.INFO)
    RequestContext.current.supervisedWhere(ctx) {
      val errMsg = CliServerMessage.log("build failed", LogLevel.ERROR)
      assertContains(errMsg.text, fansi.Color.Red("build failed").toString())
    }
  }

  test("log() prefixes every line of a module's message") {
    def text(noColor: Boolean, moduleId: Option[String]) =
      CliServerMessage.log("Found: a\nRequired: b", LogLevel.ERROR, moduleId, RequestContext(noColor = noColor)).text
    assertEquals(text(noColor = true, Some("app")), "[app] Found: a\n[app] Required: b")
    assertEquals(text(noColor = true, None), "Found: a\nRequired: b")
    assertEquals(fansi.Str(text(noColor = false, Some("app"))).plainText, "[app] Found: a\n[app] Required: b")
    assertContains(text(noColor = false, Some("app")), fansi.Color.Red("Required: b").toString())
  }

  test("fromServerNotification honors noColor from an explicit ctx on a plain (non-Ox) thread") {
    // e.g. forked-test output readers: RequestContext.current there is the default (colors on)
    val ctx = RequestContext(noColor = true)
    val notification =
      ba.sake.deder.core.ServerNotification.logError(fansi.Color.Red("boom").toString(), moduleId = Some("app-test"))
    var text = ""
    val thread = Thread.ofVirtual().start { () =>
      text = CliServerMessage.fromServerNotification(notification, ctx).collect { case l: Log => l.text }.get
    }
    thread.join()
    assertEquals(text, "[app-test] boom")
  }
}
