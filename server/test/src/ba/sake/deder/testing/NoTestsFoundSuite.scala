package ba.sake.deder.testing

class NoTestsFoundSuite extends munit.FunSuite {

  private val classesDir = FunFixture[os.Path](_ => os.temp.dir(), os.remove.all(_))

  private def isMarked(classesDir: os.Path, args: String*): Boolean =
    NoTestsFound.mark(DederTestResults.empty, discoveredTests = Seq.empty, args, classesDir).noTestsFound

  classesDir.test("marks modules that have classes but no tests") { dir =>
    assert(!isMarked(dir / "missing"))
    os.write(dir / "test.conf", "")
    assert(!isMarked(dir))
    os.write(dir / "example/Helper.class", "", createFolders = true)
    assert(isMarked(dir))
  }

  classesDir.test("doesn't mark modules when only some tests are selected") { dir =>
    os.write(dir / "Helper.class", "")
    assert(!isMarked(dir, "example.MySuite"))
    assert(!isMarked(dir, "--failed"))
    assert(isMarked(dir, "--", "--exclude-tags=Slow"))
  }
}
