package ba.sake.deder.coretasks

class SourceFilesSuite extends munit.FunSuite {

  private val dir = FunFixture[os.Path](_ => os.temp.dir(), os.remove.all(_))

  dir.test("source files are listed in the same order on every machine") { dir =>
    val names = (1 to 40).map(i => f"File$i%02d.${if i % 2 == 0 then "scala" else "java"}")
    for name <- scala.util.Random(1).shuffle(names) do {
      os.write(dir / "pkg" / name, "", createFolders = true)
      os.write(dir / "other" / name, "", createFolders = true)
    }
    os.write(dir / "pkg" / "notes.txt", "")
    val expected = Seq("other", "pkg").flatMap(folder => names.map(n => os.sub / folder / n))
    assertEquals(CoreTasks.listSourceFiles(dir).map(_.subRelativeTo(dir)), expected)
  }

  dir.test("a missing source folder has no files") { dir =>
    assertEquals(CoreTasks.listSourceFiles(dir / "missing"), Seq.empty)
  }
}
