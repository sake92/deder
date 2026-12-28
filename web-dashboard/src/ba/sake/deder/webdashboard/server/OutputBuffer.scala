package ba.sake.deder.webdashboard.server

/** The last `maxChars` of an output: a long-running app would fill the memory otherwise. */
class OutputBuffer(maxChars: Int = 200_000):
  private val text = new StringBuilder()
  private var trimmed = false

  def append(s: String): Unit = synchronized {
    text.append(s)
    // trimmed in bigger steps, not on every append
    if text.length > maxChars + maxChars / 10 then
      text.delete(0, text.length - maxChars)
      trimmed = true
  }

  def content: String = synchronized {
    if trimmed then s"[... older output dropped]\n$text" else text.toString
  }
