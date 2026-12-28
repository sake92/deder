package ba.sake.deder.webdashboard.server

import munit.FunSuite

class OutputBufferSuite extends FunSuite {

  test("keeps only the end of a long output") {
    val buffer = OutputBuffer(maxChars = 100)
    buffer.append("short")
    assertEquals(buffer.content, "short")
    for i <- 1 to 1000 do buffer.append(s"line $i\n")
    assert(buffer.content.endsWith("line 1000\n"), buffer.content)
    assert(buffer.content.startsWith("[... older output dropped]"), buffer.content)
    assert(buffer.content.length < 200, buffer.content.length)
  }
}
