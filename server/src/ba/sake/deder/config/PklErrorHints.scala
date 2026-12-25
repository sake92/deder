package ba.sake.deder.config

import org.pkl.core.PklException

/** Deder-specific hints for Pkl errors whose message alone doesn't say what to do. */
object PklErrorHints {

  def hint(e: PklException, projectDir: Option[os.Path]): String = {
    val message = Option(e.getMessage).getOrElse("")
    val noProject = projectDir.forall(dir => !os.exists(dir / PklEvaluators.ProjectFileName))
    if noProject && message.contains("no project found") then
      s"""
         |Hint: imports like `@deder/DederProject.pkl` need a PklProject file next to deder.pkl, declaring the dependencies:
         |  amends "pkl:Project"
         |  dependencies {
         |    ["deder"] { uri = "package://pkg.pkl-lang.org/github.com/sake92/deder/config@<version>" }
         |  }""".stripMargin
    else if message.contains("ba.sake.deder.config.DederPlugins#DederPlugin") then
      """
        |Hint: a plugin's schema was loaded from another copy of Deder config than deder.pkl.
        |Import plugins through PklProject dependencies (`import "@my-plugin/MyPlugin.pkl"`), not with an absolute `package://` URI.""".stripMargin
    else ""
  }
}
