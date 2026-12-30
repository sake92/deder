package ba.sake.deder.importing.common

object PklStrings {

  /** A Pkl string literal, quotes included. */
  def literal(s: String): String = {
    val escaped = s.flatMap {
      case '\\' => "\\\\"
      case '"'  => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case c    => c.toString
    }
    s"\"$escaped\""
  }
}
