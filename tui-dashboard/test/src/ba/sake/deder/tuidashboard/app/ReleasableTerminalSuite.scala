package ba.sake.deder.tuidashboard.app

import layoutz.Terminal

class ReleasableTerminalSuite extends munit.FunSuite {

  private class FakeTerminal extends Terminal {
    var input: List[Int] = Nil
    val output = new StringBuilder
    def readInput(): Int = fail("must not block in a read")
    def readInputNonBlocking(): Option[Int] = {
      val next = input.headOption
      input = input.drop(1)
      next
    }
    def write(text: String): Unit = output.append(text)
    def writeLine(text: String): Unit = output.append(text)
    def enterRawMode(): Unit = ()
    def exitRawMode(): Unit = ()
    def clearScreen(): Unit = ()
    def clearScrollback(): Unit = ()
    def hideCursor(): Unit = ()
    def showCursor(): Unit = ()
    def flush(): Unit = ()
    def close(): Unit = ()
    def terminalWidth(): Int = 80
  }

  test("reads and writes until it is released") {
    val fake = FakeTerminal()
    val terminal = ReleasableTerminal(fake)
    fake.input = List('a', 'b')
    terminal.write("frame")
    assertEquals(terminal.readInput(), 'a'.toInt)

    terminal.clearScrollback()
    terminal.write("late frame")
    assertEquals(terminal.readInput(), -1)
    assertEquals(fake.input, List('b'.toInt), "input after the release belongs to the next process")
    assertEquals(fake.output.toString, "frame")
  }

  test("releasing ends a waiting read") {
    val terminal = ReleasableTerminal(FakeTerminal())
    @volatile var result = Option.empty[Int]
    val reader = Thread(() => result = Some(terminal.readInput()))
    reader.start()
    terminal.close()
    reader.join(5000)
    assertEquals(result, Some(-1))
  }
}
