package ba.sake.deder

import java.util.zip.ZipFile
import scala.jdk.CollectionConverters.*

/** `deder new` templates for Scala.js, Scala Native and cross-building. Slow: they link JS and native code. */
class NewProjectPlatformsSuite extends NewProjectSupport {

  override def munitTests(): Seq[Test] =
    super.munitTests().map(_.tag(new munit.Tag("Slow")))

  test("every template creates exactly its files") {
    val parent = RepoRoot.path / "tmp" / s"new-all-${System.nanoTime()}"
    os.makeDir.all(parent)
    val list = executeDederCommand(parent, "new", "--list")
    assert(list.exitCode == 0, list.err.text())
    val templates = list.out.lines().map(_.trim.takeWhile(_ != ' ')).filter(_.nonEmpty)
    assertEquals(templates.toSet, Set("hello", "scalajs", "scalanative", "cross", "plugin"))

    val prefix = "ba/sake/deder/client/templates/"
    val resources = {
      val jar = ZipFile(dederClientPath)
      try jar.entries().asScala.map(_.getName).filter(n => n.startsWith(prefix) && !n.endsWith("/")).toSeq
      finally jar.close()
    }
    for template <- templates do {
      val res = executeDederCommand(parent, "new", s"demo-$template", "-t", template)
      assert(res.exitCode == 0, s"$template: " + res.out.text() + res.err.text())
      val projectPath = parent / s"demo-$template"
      val created = os.walk(projectPath).filter(os.isFile(_)).map(_.relativeTo(projectPath).toString).toSet
      // every file of the template is created (with placeholders in its name filled in), and nothing else
      val expected = resources
        .filter(_.startsWith(s"$prefix$template/"))
        .map(_.stripPrefix(s"$prefix$template/").replace("{{className}}", s"Demo${template.capitalize}"))
        .toSet ++ Set(".gitignore")
      assertEquals(created, expected, template)
      for file <- created do
        assert(!os.read(projectPath / os.RelPath(file)).contains("{{"), s"$template/$file")
    }
  }

  for (template, suites) <- Seq("scalajs" -> 1, "scalanative" -> 1, "cross" -> 6) do
    test(s"$template template passes its tests") {
      withNewProject(template) { projectPath =>
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "test")
        assert(res.exitCode == 0, res.out.text() + res.err.text())
        assert(res.out.text().contains(s"Suites: $suites passed"), res.out.text())
      }
    }
}
