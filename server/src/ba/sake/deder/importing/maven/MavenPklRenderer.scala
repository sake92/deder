package ba.sake.deder.importing.maven

import ba.sake.deder.importing.{DederPklRenderer, PublishInfo}

/** Renders a [[MavenBuild]] as `deder.pkl`: one `CreateJavaModules` (or `CreateScalaModules`) with the Maven layout per
  * Maven module.
  */
object MavenPklRenderer {

  def render(build: MavenBuild): String = {
    val header =
      s"""amends "https://sake92.github.io/deder/config/${DederPklRenderer.DederVersion}/DederProject.pkl""""
    val repos = Option.when(build.repositories.nonEmpty) {
      val entries = build.repositories.map(url => s"new MavenRepository { url = ${str(url)} }")
      block("repositories", entries).mkString("\n")
    }
    val modules = build.modules.map(renderModule)
    val modulesBlock =
      block("modules", build.modules.flatMap(m => Seq(s"${m.varName}.main", s"${m.varName}.test"))).mkString("\n")
    (Seq(header) ++ repos ++ modules ++ Seq(modulesBlock)).mkString("", "\n\n", "\n")
  }

  private def renderModule(m: MavenModuleDef): String = {
    val (builder, moduleClass) =
      if m.scalaVersion.isDefined then ("CreateScalaModules", "ScalaModule") else ("CreateJavaModules", "JavaModule")

    val templateProps = Seq(
      m.scalaVersion.map(v => s"scalaVersion = ${str(v)}"),
      m.javaVersion.map(v => s"javaVersion = ${str(v)}"),
      listing("scalacOptions", m.scalacOptions),
      listing("javacOptions", m.javacOptions),
      m.mainClass.map(c => s"mainClass = ${str(c)}"),
      listing("sources", m.extraSources),
      listing("resources", m.extraResources),
      listing("deps", m.deps),
      listing("compileOnlyDeps", m.compileOnlyDeps),
      listing("javacAnnotationProcessorDeps", m.annotationProcessorDeps),
      listing("jars", m.jars),
      refListing("moduleDeps", m.moduleDeps)
    ).flatten ++ m.publish.toSeq.flatMap(renderPublish)

    val testProps = Seq(
      Option.when(m.serialTests)("testParallelism = 1"),
      listing("jvmOptions", m.testJvmOptions),
      listing("sources", m.extraTestSources),
      listing("resources", m.extraTestResources),
      listing("deps", m.testDeps),
      refListing("moduleDeps", m.testModuleDeps)
    ).flatten

    val lines = Seq.newBuilder[String]
    lines += s"local const ${m.varName} = new $builder {"
    lines += s"  root = ${str(m.root)}"
    lines += s"  id = ${str(m.id)}"
    lines += """  layout = "maven""""
    lines ++= block(s"template = new $moduleClass", templateProps).map(indent(_, 1))
    if testProps.nonEmpty then lines ++= block("testTemplate = (template.asTest())", testProps).map(indent(_, 1))
    lines += "}.get"
    lines.result().mkString("\n")
  }

  private def renderPublish(p: MavenPublish): Seq[String] = {
    val info = p.info
    val pomProps = Seq(
      Some(s"groupId = ${str(info.organization)}"),
      Some(s"artifactId = ${str(info.artifactName)}"),
      Option.when(info.version.nonEmpty)(s"version = ${str(info.version)}"),
      info.description.map(d => s"description = ${str(d)}"),
      info.homepage.map(h => s"url = ${str(h)}")
    ).flatten ++
      Option
        .when(info.licenses.nonEmpty)(
          block(
            "licenses",
            info.licenses.map(l => s"new PomLicense { name = ${str(l.name)}; url = ${str(l.url)} }")
          )
        )
        .toSeq
        .flatten ++
      Option
        .when(info.developers.nonEmpty)(
          block(
            "developers",
            info.developers.map(d =>
              s"new PomDeveloper { id = ${str(d.id)}; name = ${str(d.name)}; email = ${str(d.email)} }"
            )
          )
        )
        .toSeq
        .flatten ++
      info.scmInfo.toSeq.flatMap { scm =>
        block(
          "scm",
          Seq(s"url = ${str(scm.browseUrl)}", s"connection = ${str(scm.connection)}") ++
            scm.devConnection.map(dc => s"developerConnection = ${str(dc)}")
        )
      }
    val publishTo = p.repository.map(r => s"publishTo = new MavenRepo { id = ${str(r.id)}; url = ${str(r.url)} }")
    Seq("publish = true") ++ block("pomSettings", pomProps) ++ publishTo
  }

  private def listing(name: String, values: Seq[String]): Option[String] =
    Option.when(values.nonEmpty)(block(name, values.map(str)).mkString("\n"))

  private def refListing(name: String, refs: Seq[String]): Option[String] =
    Option.when(refs.nonEmpty)(block(name, refs).mkString("\n"))

  /** `header {`, the entries indented one level, `}`. Entries may span several lines. */
  private def block(header: String, entries: Seq[String]): Seq[String] =
    Seq(s"$header {") ++ entries.flatMap(_.split("\n")).map(indent(_, 1)) ++ Seq("}")

  private def indent(line: String, level: Int): String = ("  " * level) + line

  /** A Pkl string literal. */
  private def str(s: String): String = {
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
