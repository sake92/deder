package ba.sake.deder.tuidashboard.app

import layoutz.*

/** Size of the area to draw in. */
case class ScreenSize(width: Int, height: Int)

object ScreenSize {
  val Default = ScreenSize(80, 24)

  /** Parses the output of `stty size`: rows and columns. */
  def parse(sttySize: String): Option[ScreenSize] = sttySize.trim.split("\\s+") match {
    case Array(rows, columns) =>
      for r <- rows.toIntOption; c <- columns.toIntOption if r > 0 && c > 0 yield ScreenSize(c, r)
    case _ => None
  }
}

case class Span(text: String, color: Color = Color.NoColor, bold: Boolean = false) {
  def render: String = {
    val colored = Text(text).color(color)
    if bold then colored.style(Style.Bold).render else colored.render
  }
}

/** One line of the screen, cut or padded to an exact width, so panels always line up. */
case class Line(spans: Span*) {
  def width: Int = spans.map(_.text.length).sum

  def ++(other: Line): Line = Line((spans ++ other.spans)*)

  /** Exactly `width` characters. */
  def fit(width: Int): Line = {
    val space = width max 0
    if this.width <= space then Line((spans ++ Seq(Span(" " * (space - this.width))))*)
    else {
      var left = space
      val cut = spans.flatMap { span =>
        val text = Widgets.cut(span.text, left)
        left -= text.length
        if text.isEmpty then None else Some(span.copy(text = text))
      }
      Line(cut*)
    }
  }

  def render: String = spans.map(_.render).mkString
  def plain: String = spans.map(_.text).mkString

  def highlighted: String = Text(plain).style(Style.Reverse).render
}

object Line {
  val Empty: Line = Line()
  def of(text: String, color: Color = Color.NoColor): Line = Line(Span(text, color))
}

object Widgets {

  /** Cuts the text to `width`, with "…" if it was longer. */
  def cut(text: String, width: Int): String =
    if text.length <= width then text
    else if width <= 0 then ""
    else text.take(width - 1) + "…"

  /** Cuts or pads the text to exactly `width`. */
  def column(text: String, width: Int): String = cut(text, width).padTo(width, ' ')

  def columnRight(text: String, width: Int): String = {
    val short = cut(text, width)
    " " * (width - short.length) + short
  }

  /** First visible item, so that the selected one is visible, in the middle when possible. */
  def windowStart(selected: Int, total: Int, height: Int): Int =
    (selected - height / 2).min(total - height).max(0)

  /** A bordered box of exactly `size`. Its content is cut to fit. */
  def panel(title: String, size: ScreenSize, focused: Boolean, note: String = "")(rows: Seq[String]): String = {
    val inner = size.width - 2
    val color = if focused then Color.Cyan else Color.BrightBlack
    def border(s: String) = Span(s, color).render
    val shownTitle = cut(s" $title ", inner - 2)
    val shownNote = if note.isEmpty then "" else cut(s" $note ", inner - 2)
    val top = border("╭─") + Span(shownTitle, if focused then Color.Cyan else Color.NoColor, bold = focused).render +
      border("─" * (inner - 1 - shownTitle.length) + "╮")
    val bottom = border("╰" + "─" * (inner - 1 - shownNote.length) + shownNote + "─╯")
    val blank = " " * inner
    val body = rows.take(size.height - 2).padTo(size.height - 2, blank).map(row => border("│") + row + border("│"))
    (Seq(top) ++ body ++ Seq(bottom)).mkString("\n")
  }

  /** A panel with a list, scrolled so the selected item is visible. */
  def listPanel[T](title: String, size: ScreenSize, focused: Boolean, items: Seq[T], selected: Int, emptyText: String)(
      line: T => Line
  ): String = {
    val inner = size.width - 2
    val height = size.height - 2
    val start = windowStart(selected, items.size, height)
    val rows =
      if items.isEmpty then Seq(Line.of(s"  $emptyText", Color.BrightBlack).fit(inner).render)
      else
        items.slice(start, start + height).zipWithIndex.map { (item, i) =>
          val isSelected = start + i == selected
          val full = (Line.of(if isSelected then "› " else "  ") ++ line(item)).fit(inner)
          if isSelected && focused then full.highlighted else full.render
        }
    val note = if items.size > height then s"${selected + 1}/${items.size}" else ""
    panel(title, size, focused, note)(rows)
  }

  /** Splits text into lines of at most `width`, without colors and control characters. */
  def wrapText(text: String, width: Int): Seq[String] =
    text
      .replaceAll("\u001b\\[[0-9;?]*[a-zA-Z]", "")
      .replace("\t", "    ")
      .linesIterator
      .map(_.filterNot(_.isControl))
      .flatMap(line => if line.isEmpty then Seq("") else line.grouped(width max 1).toSeq)
      .toSeq

  def duration(millis: Long): String =
    if millis < 1000 then s"${millis max 0}ms"
    else if millis < 60_000 then s"${millis / 1000}.${millis % 1000 / 100}s"
    else if millis < 3_600_000 then f"${millis / 60_000}m ${millis / 1000 % 60}%02ds"
    else f"${millis / 3_600_000}h ${millis / 60_000 % 60}%02dm"
}
