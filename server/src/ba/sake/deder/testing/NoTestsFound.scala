package ba.sake.deder.testing

/** Marks results of modules that have test classes, but where no tests were found. Otherwise they look like modules whose
  * tests passed. Modules without any test classes only get `hasNoTests`: it is normal that a module has no tests.
  */
object NoTestsFound {

  /** @param args
    *   arguments of the test task. When they select tests (or `--failed` ones), it is normal that a module has none.
    */
  def mark(
      results: DederTestResults,
      discoveredTests: Seq[DiscoveredFrameworkTests],
      args: Seq[String],
      classesDir: os.Path
  ): DederTestResults = {
    val runsAllTests = DederTestOptions.fromArgs(args).testSelectors.isEmpty
    val hasNoTests = runsAllTests && discoveredTests.forall(_.testClasses.isEmpty)
    results.copy(noTestsFound = hasNoTests && hasClasses(classesDir), hasNoTests = hasNoTests)
  }

  private def hasClasses(classesDir: os.Path): Boolean =
    os.exists(classesDir) && os.walk.stream(classesDir).exists(_.ext == "class")
}
