package ba.sake.deder.testing

import sbt.testing.{Selector, SuiteSelector, TestSelector}

/** Selects one test by the name in its events. The frameworks below need something else than that name. */
private[testing] object TestNameSelector {

  def forFramework(frameworkClassName: String, testName: String): Selector =
    frameworkClassName match {
      // They split the names at commas, and match each part as a regex. JUnit 4 and munit before 1.3 match it only with
      // the part of the test's name before its first `(`, so tests with the same name until there run too.
      case "munit.Framework" | "com.novocode.junit.JUnitFramework" =>
        val (start, rest) = testName.span(_ != '(')
        new TestSelector(quoteWithoutCommas(start) + (if rest.isEmpty then "" else s"(?:${quoteWithoutCommas(rest)})?"))
      // Names in events have the sections too, e.g. `A list should::add an element`. Selected by its last part the test
      // runs without the sections, so its event has another name. That's why the whole class runs.
      case "org.specs2.runner.Specs2Framework" if testName.contains("::") => new SuiteSelector
      case _                                                              => new TestSelector(testName)
    }

  /** A regex that matches only `s`, without any special characters except in `\x{...}`. */
  private def quoteWithoutCommas(s: String): String =
    s.codePoints().toArray.map { c =>
      if Character.isLetterOrDigit(c) || c == ' ' || c == '_' then Character.toString(c) else f"\\x{$c%x}"
    }.mkString
}
