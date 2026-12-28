package ba.sake.deder.tuidashboard.app

import layoutz.Terminal

/** Lets go of the terminal when the dashboard's UI loop ends, so another process can use it.
  *
  * layoutz doesn't wait for its threads on exit: the input thread would stay blocked in a read and take the next
  * process's first input, and the render thread could still draw a frame over its output.
  */
final class ReleasableTerminal(underlying: Terminal) extends Terminal {
  private var released = false

  /** Polls instead of blocking, returns -1 (not a key) once released. */
  def readInput(): Int = {
    var input = readInputNonBlocking()
    while input.isEmpty && !isReleased do {
      Thread.sleep(10)
      input = readInputNonBlocking()
    }
    input.getOrElse(-1)
  }

  def readInputNonBlocking(): Option[Int] = synchronized {
    if released then None else underlying.readInputNonBlocking()
  }

  def write(text: String): Unit = ifHeld(underlying.write(text))
  def writeLine(text: String): Unit = ifHeld(underlying.writeLine(text))

  /** The last thing layoutz does before it closes the terminal, frames drawn after it would stay on the screen. */
  def clearScrollback(): Unit = synchronized {
    released = true
    underlying.clearScrollback()
  }

  def close(): Unit = synchronized {
    released = true
    underlying.close()
  }

  def enterRawMode(): Unit = underlying.enterRawMode()
  def exitRawMode(): Unit = underlying.exitRawMode()
  def clearScreen(): Unit = ifHeld(underlying.clearScreen())
  def hideCursor(): Unit = ifHeld(underlying.hideCursor())
  def showCursor(): Unit = underlying.showCursor()
  def flush(): Unit = underlying.flush()
  def terminalWidth(): Int = underlying.terminalWidth()

  private def isReleased: Boolean = synchronized(released)
  private def ifHeld(f: => Unit): Unit = synchronized(if !released then f)
}
