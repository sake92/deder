package ba.sake.deder.importing.scalacli

/** A `//> using` directive. The import reads those that `scala-cli export` leaves out from the sources.
  *
  * @param name
  *   as written, e.g. `test.java-opt`
  * @param isTest
  *   whether it applies only to tests, because of its name or its file
  */
case class ScalaCliDirective(name: String, values: Seq[String], isTest: Boolean, file: os.Path) {

  /** Without `test.`, the same for all spellings of a name: `javaopt` for `javaOpt` and `test.java-opt`. */
  def key: String = name.toLowerCase.replace("-", "").stripPrefix("test.")
}

object ScalaCliDirective {

  private val Directive = """//>\s*using\s+(\S+)(?:\s+(.*))?""".r
  private val Value = """"((?:[^"\\]|\\.)*)"|(\S+)""".r

  def parse(file: os.Path, lines: Seq[String], inTestFile: Boolean): Seq[ScalaCliDirective] =
    lines.map(_.trim).collect { case Directive(name, values) =>
      ScalaCliDirective(name, parseValues(Option(values).getOrElse("")), inTestFile || name.startsWith("test."), file)
    }

  /** Values are separated by spaces, or by commas and spaces. */
  private def parseValues(values: String): Seq[String] =
    Value.findAllMatchIn(values).toSeq
      .map(m => Option(m.group(1)).map(_.replaceAll("""\\(.)""", "$1")).getOrElse(m.group(2).stripSuffix(",")))
      .filter(_.nonEmpty)
}
