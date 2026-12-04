package ba.sake.deder.cli

/** Module colors shared by exec logs and the module listings. */
object ModuleColors {

  /** The module id in its color, or as is when colors are off. */
  def colorize(moduleId: String, noColor: Boolean): String =
    if noColor then moduleId else attr(moduleId)(moduleId).render

  /** Stable per-module color; `-test`/`-main` modules get a nearby hue of their base module. */
  def attr(moduleId: String): fansi.Attr = {
    val base = moduleId.stripSuffix("-test").stripSuffix("-main")
    val hue = spreadHash(base) % 360
    val offset = if moduleId.endsWith("-test") then 15 else if moduleId.endsWith("-main") then -15 else 0
    val h = (hue + offset + 360) % 360
    val (r, g, b) = hslToRgb(h, 0.7, 0.6) // h, s, l
    fansi.Color.True(r, g, b)
  }

  /** Positional-weighted ASCII hash for good hue spread on short strings. */
  private def spreadHash(s: String): Int =
    s.zipWithIndex.map((c, i) => c.toInt * (i + 1)).sum

  /** HSL → RGB. h in [0,360), s,l in [0,1]. Returns (r,g,b) each in [0,255]. */
  private def hslToRgb(h: Int, s: Double, l: Double): (Int, Int, Int) = {
    val c = (1 - math.abs(2 * l - 1)) * s
    val hh = h / 60.0
    val x = c * (1 - math.abs(hh % 2 - 1))
    val m = l - c / 2
    val (r1, g1, b1) = hh.toInt match {
      case 0 => (c, x, 0.0)
      case 1 => (x, c, 0.0)
      case 2 => (0.0, c, x)
      case 3 => (0.0, x, c)
      case 4 => (x, 0.0, c)
      case _ => (c, 0.0, x)
    }
    (((r1 + m) * 255).toInt, ((g1 + m) * 255).toInt, ((b1 + m) * 255).toInt)
  }
}
