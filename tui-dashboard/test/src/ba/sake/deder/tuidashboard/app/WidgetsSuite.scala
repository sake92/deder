package ba.sake.deder.tuidashboard.app

import munit.FunSuite

class WidgetsSuite extends FunSuite {

  test("a line is cut or padded to an exact width") {
    val line = Line(Span("abc"), Span("def"))
    assertEquals(line.fit(8).plain, "abcdef  ")
    assertEquals(line.fit(6).plain, "abcdef")
    assertEquals(line.fit(5).plain, "abcd…")
    assertEquals(line.fit(2).plain, "a…")
    assertEquals(line.fit(0).plain, "")
  }

  test("a list is scrolled so the selected item is visible") {
    assertEquals(Widgets.windowStart(selected = 0, total = 20, height = 5), 0)
    assertEquals(Widgets.windowStart(selected = 10, total = 20, height = 5), 8)
    assertEquals(Widgets.windowStart(selected = 19, total = 20, height = 5), 15)
    assertEquals(Widgets.windowStart(selected = 2, total = 3, height = 5), 0)
  }

  test("wrapText removes colors and splits long lines") {
    assertEquals(Widgets.wrapText("\u001b[31mabcdef\u001b[0m\n\nx\ty", 4), Seq("abcd", "ef", "", "x   ", " y"))
  }

  test("durations are readable") {
    assertEquals(
      Seq(-1L, 999L, 3240L, 125_000L, 3_720_000L).map(Widgets.duration),
      Seq("0ms", "999ms", "3.2s", "2m 05s", "1h 02m")
    )
  }

  test("the size of the terminal is parsed from stty") {
    assertEquals(ScreenSize.parse("24 80\n"), Some(ScreenSize(80, 24)))
    assertEquals(ScreenSize.parse("0 0"), None)
    assertEquals(ScreenSize.parse(""), None)
  }
}
