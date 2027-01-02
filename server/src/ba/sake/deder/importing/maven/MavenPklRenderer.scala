package ba.sake.deder.importing.maven

import ba.sake.deder.importing.common.{DederPklRenderer, PklStrings, PublishInfo, SharedListings}

/** Renders a [[MavenBuild]] as `deder.pkl`: one `CreateJavaModules` (or `CreateScalaModules`) with the Maven layout per
  * Maven module.
  */
object MavenPklRenderer {

  def render(build: MavenBuild): String = {
    val header = DederPklRenderer.Amends
    val repos = Option.when(build.repositories.nonEmpty) {
      val entries = build.repositories.map(url => s"new MavenRepository { url = ${str(url)} }")
      block("repositories", entries).mkString("\n")
    }
    val shared = sharedSettings(build)
    val modules = build.modules.map(renderModule(_, shared))
    val modulesBlock =
      block("modules", build.modules.flatMap(m => Seq(s"${m.varName}.main", s"${m.varName}.test"))).mkString("\n")
    (Seq(header) ++ repos ++ renderShared(shared) ++ modules ++ Seq(modulesBlock)).mkString("", "\n\n", "\n")
  }

  // ---- settings shared by modules, usually from a common parent POM ----

  /** What a template is made of besides its listings. Only modules that have all of these the same can share one. */
  private case class TemplateBase(
      scalaVersion: Option[String],
      javaVersion: Option[String],
      bomDeps: Seq[String],
      forcedVersions: Seq[String]
  )

  private case class SharedTemplate(name: String, base: TemplateBase, listings: Map[String, Seq[String]])

  /** @param consts
    *   whole lists used by several modules, with a name for each
    * @param testDeps
    *   what the `deps` of tests start with, and its name
    */
  private case class SharedSettings(
      consts: Seq[(Seq[String], String)],
      templates: Seq[SharedTemplate],
      testDeps: Option[(Seq[String], String)],
      pom: Option[(PublishInfo, String)]
  ) {
    def templateOf(m: MavenModuleDef): Option[SharedTemplate] = templates.find(_.base == templateBase(m))
  }

  private def templateBase(m: MavenModuleDef): TemplateBase =
    TemplateBase(m.scalaVersion, m.javaVersion, m.bomDeps, m.forcedVersions)

  // `moduleDeps` can't be shared: a template can't depend on a module that is made from it
  private def templateListings(m: MavenModuleDef): Seq[(String, Seq[String])] = Seq(
    "scalacOptions" -> m.scalacOptions,
    "javacOptions" -> m.javacOptions,
    "sources" -> m.extraSources,
    "resources" -> m.extraResources,
    "deps" -> m.deps,
    "compileOnlyDeps" -> m.compileOnlyDeps,
    "javacAnnotationProcessorDeps" -> m.annotationProcessorDeps
  )

  private def sharedSettings(build: MavenBuild): SharedSettings = {
    import SharedListings.{MinSavedLines, commonPrefix}
    def usedTwice(lists: Seq[Seq[String]]) =
      lists.filter(_.nonEmpty).distinct.filter(l => lists.count(_ == l) > 1)
    val lists = usedTwice(build.modules.map(_.bomDeps)).map(_ -> "boms") ++
      usedTwice(build.modules.map(_.forcedVersions)).map(_ -> "managedVersions") ++
      usedTwice(build.modules.map(_.testJvmOptions))
        .filter(l => (build.modules.count(_.testJvmOptions == l) - 1) * l.size >= MinSavedLines)
        .map(_ -> "testJvmOptions")

    val templates = build.modules.groupBy(templateBase).toSeq.sortBy((_, ms) => build.modules.indexOf(ms.head)).flatMap { (base, ms) =>
      val prefixes = templateListings(ms.head).map(_._1).map { name =>
        name -> commonPrefix(ms.map(m => templateListings(m).toMap.apply(name)))(_ => 1)
      }
      Option.when(prefixes.map(_._2._2).sum >= MinSavedLines)(base -> prefixes.map((name, p) => name -> p._1).toMap)
    }

    val (testDeps, savedTestLines) = commonPrefix(build.modules.map(_.testDeps))(_ => 1)
    val sharedTestDeps = Option.when(savedTestLines >= MinSavedLines)(testDeps)

    val published = build.modules.flatMap(_.publish).map(_.info)
    val pom = published.headOption.filter { p =>
      published.size > 1 &&
      published.forall(o => o.organization == p.organization && o.licenses == p.licenses && o.developers == p.developers)
    }.map { p =>
      p.copy(
        artifactName = "",
        version = if published.forall(_.version == p.version) then p.version else "",
        description = p.description.filter(_ => published.forall(_.description == p.description)),
        homepage = p.homepage.filter(_ => published.forall(_.homepage == p.homepage)),
        scmInfo = p.scmInfo.filter(_ => published.forall(_.scmInfo == p.scmInfo))
      )
    }.filter(p => pomProperties(p, None).size * (published.size - 1) >= MinSavedLines)

    // names of modules come first, so they stay the same
    val names = MavenProjectAnalyzer
      .uniqueVarNames(
        build.modules.map(_.varName) ++ lists.map(_._2) ++ templates.map(_ => "commonTemplate") ++
          sharedTestDeps.map(_ => "commonTestDeps") ++ pom.map(_ => "basePomSettings")
      )
      .drop(build.modules.size)
    val (constNames, otherNames) = names.splitAt(lists.size)
    val (templateNames, lastNames) = otherNames.splitAt(templates.size)
    SharedSettings(
      lists.map(_._1).zip(constNames),
      templates.zip(templateNames).map { case ((base, listings), name) => SharedTemplate(name, base, listings) },
      sharedTestDeps.map(_ -> lastNames.head),
      pom.map(_ -> lastNames.last)
    )
  }

  private def renderShared(shared: SharedSettings): Seq[String] = {
    def const(name: String, values: Seq[String]) = block(s"local const $name: Listing<String> = new", values.map(str)).mkString("\n")
    shared.consts.map((values, name) => const(name, values)) ++
      shared.pom.map((info, name) => block(s"local const $name = new PomSettings", pomProperties(info, None)).mkString("\n")) ++
      shared.templates.map { t =>
        val listings = t.listings.toSeq.sortBy((name, _) => listingOrder.indexOf(name)).flatMap((name, values) => listing(name, values))
        val (options, deps) = listings.partition(l => l.startsWith("scalacOptions") || l.startsWith("javacOptions"))
        val moduleClass = if t.base.scalaVersion.isDefined then "ScalaModule" else "JavaModule"
        block(s"local const ${t.name} = new $moduleClass", versionProps(t.base) ++ options ++ managedProps(t.base, shared) ++ deps)
          .mkString("\n")
      } ++
      shared.testDeps.map((values, name) => const(name, values))
  }

  private val listingOrder = Seq(
    "scalacOptions", "javacOptions", "sources", "resources", "deps", "compileOnlyDeps", "javacAnnotationProcessorDeps"
  )

  private def versionProps(base: TemplateBase): Seq[String] =
    base.scalaVersion.map(v => s"scalaVersion = ${str(v)}").toSeq ++ base.javaVersion.map(v => s"javaVersion = ${str(v)}")

  private def managedProps(base: TemplateBase, shared: SharedSettings): Seq[String] =
    (constListing("bomDeps", base.bomDeps, shared) ++ constListing("forcedVersions", base.forcedVersions, shared)).toSeq

  private def constListing(name: String, values: Seq[String], shared: SharedSettings): Option[String] =
    shared.consts.collectFirst { case (`values`, const) => s"$name = $const" }.orElse(listing(name, values))

  // ---- modules ----

  private def renderModule(m: MavenModuleDef, shared: SharedSettings): String = {
    val (builder, moduleClass) =
      if m.scalaVersion.isDefined then ("CreateScalaModules", "ScalaModule") else ("CreateJavaModules", "JavaModule")
    val template = shared.templateOf(m)
    val listings = templateListings(m).toMap

    /** What the template doesn't have, or the whole listing if it starts with something else. */
    def ownListing(name: String): Option[String] =
      amendingListing(name, listings(name), template.fold(Seq.empty)(_.listings.getOrElse(name, Seq.empty)))

    val base = templateBase(m)
    val templateProps =
      (if template.isEmpty then versionProps(base) else Seq.empty) ++ Seq(
        ownListing("scalacOptions"),
        ownListing("javacOptions"),
        Option.when(m.multiReleaseSources.nonEmpty)(
          block("multiReleaseSources", m.multiReleaseSources.map(renderMultiReleaseSources)).mkString("\n")
        ),
        m.mainClass.map(c => s"mainClass = ${str(c)}"),
        ownListing("sources"),
        ownListing("resources")
      ).flatten ++ (if template.isEmpty then managedProps(base, shared) else Seq.empty) ++ Seq(
        ownListing("deps"),
        ownListing("compileOnlyDeps"),
        ownListing("javacAnnotationProcessorDeps"),
        refListing("javacAnnotationProcessorModuleDeps", m.annotationProcessorModuleDeps),
        listing("jars", m.jars),
        refListing("moduleDeps", m.moduleDeps)
      ).flatten ++ m.publish.toSeq.flatMap(renderPublish(_, shared.pom))

    val testDeps = shared.testDeps match {
      case Some((common, name)) if m.testDeps.startsWith(common) =>
        Some(block("deps", Seq(s"...$name") ++ m.testDeps.drop(common.size).map(str)).mkString("\n"))
      case _ => listing("deps", m.testDeps)
    }
    val testProps = Seq(
      m.testJavaVersion.map(v => s"javaVersion = ${str(v)}"),
      listing("javacOptions", m.testJavacOptions),
      Option.when(m.serialTests)("testParallelism = 1"),
      constListing("jvmOptions", m.testJvmOptions, shared),
      Option.when(m.testEnv.nonEmpty)(
        block("forkEnv", m.testEnv.map((name, value) => s"[${str(name)}] = ${str(value)}")).mkString("\n")
      ),
      // asTest() takes these from the main module
      amendingListing("sources", m.extraTestSources, m.extraSources),
      amendingListing("resources", m.extraTestResources, m.extraResources),
      testDeps,
      listing("javacAnnotationProcessorDeps", m.testAnnotationProcessorDeps),
      refListing("javacAnnotationProcessorModuleDeps", m.testAnnotationProcessorModuleDeps),
      refListing("moduleDeps", m.testModuleDeps)
    ).flatten

    val lines = Seq.newBuilder[String]
    lines += s"local const ${m.varName} = new $builder {"
    lines += s"  root = ${str(m.root)}"
    lines += s"  id = ${str(m.id)}"
    lines += """  layout = "maven""""
    lines ++= block(s"template = ${template.fold(s"new $moduleClass")(t => s"(${t.name})")}", templateProps).map(indent(_, 1))
    if testProps.nonEmpty then lines ++= block("testTemplate = (template.asTest())", testProps).map(indent(_, 1))
    lines += "}.get"
    lines.result().mkString("\n")
  }

  private def renderMultiReleaseSources(s: MavenMultiReleaseSources): String =
    block(
      s"[${str(s.javaVersion)}]",
      Seq(listing("sources", s.sources), listing("javacOptions", s.javacOptions)).flatten
    ).mkString("\n")

  private def renderPublish(p: MavenPublish, pomBase: Option[(PublishInfo, String)]): Seq[String] = {
    val pomSettings = pomBase match {
      case Some((base, name)) => block(s"pomSettings = ($name)", pomProperties(p.info, Some(base)))
      case None               => block("pomSettings", pomProperties(p.info, None))
    }
    val publishTo = p.repository.map(r => s"publishTo = new MavenRepo { id = ${str(r.id)}; url = ${str(r.url)} }")
    Seq("publish = true") ++ pomSettings ++ publishTo
  }

  /** @param base
    *   the shared settings that these amend. Without them, `info` can be the shared ones, which have no `artifactId`.
    */
  private def pomProperties(info: PublishInfo, base: Option[PublishInfo]): Seq[String] = {
    // what isn't the same as in the base
    def own[T](value: PublishInfo => T): Option[T] = Option.when(!base.exists(value(_) == value(info)))(value(info))
    own(_.organization).map(o => s"groupId = ${str(o)}").toSeq ++
      Option.when(info.artifactName.nonEmpty)(s"artifactId = ${str(info.artifactName)}") ++
      own(_.version).filter(_.nonEmpty).map(v => s"version = ${str(v)}") ++
      own(_.description).flatten.map(d => s"description = ${str(d)}") ++
      own(_.homepage).flatten.map(h => s"url = ${str(h)}") ++
      own(_.licenses).filter(_.nonEmpty).toSeq.flatMap(ls =>
        block("licenses", ls.map(l => s"new PomLicense { name = ${str(l.name)}; url = ${str(l.url)} }"))
      ) ++
      own(_.developers).filter(_.nonEmpty).toSeq.flatMap(ds =>
        block("developers", ds.map(_.pkl))
      ) ++
      own(_.scmInfo).flatten.toSeq.flatMap { scm =>
        block(
          "scm",
          Seq(s"url = ${str(scm.browseUrl)}", s"connection = ${str(scm.connection)}") ++
            scm.devConnection.map(dc => s"developerConnection = ${str(dc)}")
        )
      }
  }

  /** What `inherited` doesn't have, or the whole listing if it starts with something else. */
  private def amendingListing(name: String, values: Seq[String], inherited: Seq[String]): Option[String] =
    if values.startsWith(inherited) then listing(name, values.drop(inherited.size))
    else if values.isEmpty then Some(s"$name = new Listing {}")
    else Some(block(s"$name = new Listing", SharedListings.replacing(name, values.map(str))).mkString("\n"))

  private def listing(name: String, values: Seq[String]): Option[String] =
    Option.when(values.nonEmpty)(block(name, values.map(str)).mkString("\n"))

  private def refListing(name: String, refs: Seq[String]): Option[String] =
    Option.when(refs.nonEmpty)(block(name, refs).mkString("\n"))

  /** `header {`, the entries indented one level, `}`. Entries may span several lines. */
  private def block(header: String, entries: Seq[String]): Seq[String] =
    Seq(s"$header {") ++ entries.flatMap(_.split("\n")).map(indent(_, 1)) ++ Seq("}")

  private def indent(line: String, level: Int): String = ("  " * level) + line

  private def str(s: String): String = PklStrings.literal(s)
}
