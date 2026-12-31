package ba.sake.deder.importing.scalacli

import ba.sake.deder.importing.common.{DederPklRenderer, ImportingUtils, PklStrings}

/** A Scala CLI project mapped to a Deder module and its test module, with main code in `src/` and tests in `test/`.
  *
  * @param moves
  *   files to move so main and test code are in separate directories (Deder's sources are whole directories)
  */
case class ScalaCliProject(
    id: String,
    exported: ScalaCliExport,
    deps: Seq[String],
    compileOnlyDeps: Seq[String],
    testDeps: Seq[String],
    repositories: Seq[String],
    resources: Seq[String],
    testResources: Seq[String],
    hasTests: Boolean,
    moves: Seq[(os.Path, os.Path)],
    warnings: Seq[String]
)

object ScalaCliProject {

  val MainDir = "src"
  val TestDir = "test"

  private val JvmDirective = """//>\s*using\s+jvm\s+"?([^"\s]+)"?""".r
  private val BuildInfoDirective = """//>\s*using\s+buildInfo(\s+"?true"?)?""".r

  private val IgnoredResolvers = Set(
    "https://repo1.maven.org/maven2",
    "https://repo.maven.apache.org/maven2"
  )

  def analyze(exported: ScalaCliExport, root: os.Path): ScalaCliProject = {
    val warnings = Seq.newBuilder[String]
    val main = exported.scopes.getOrElse("main", ScalaCliScope())
    val test = exported.scopes.getOrElse("test", ScalaCliScope())
    val binary = scalaBinaryVersion(exported.scalaVersion)

    def format(d: ScalaCliDependency): String = formatDependency(d, binary)
    val deps = main.dependencies.map(format).distinct
    // the test scope repeats the main scope's dependencies and resource dirs
    val testDeps = test.dependencies.map(format).distinct.filterNot(deps.contains)

    def relativeDirs(dirs: Seq[String]): Seq[String] = dirs.flatMap { d =>
      val path = os.Path(d)
      if path == root || !path.startsWith(root) then {
        warnings += s"Skipped resource directory $d: it must be a subdirectory of the project"
        None
      } else Some(path.relativeTo(root).toString)
    }.distinct
    val resources = relativeDirs(main.resourceDirs)
    val testResources = relativeDirs(test.resourceDirs).filterNot(resources.contains)

    val (mainFiles, testFiles) = (sourceFiles(main.sources, root, warnings), sourceFiles(test.sources, root, warnings))
    val moves = planMoves(root, mainFiles, testFiles)
    moves.collect { case (from, _) if hasDirectives(from) => from }.foreach { f =>
      warnings += s"${f.relativeTo(root)} has `//> using` directives: check relative paths in them after the move"
    }

    // from the sources: the export has no buildInfo, and always a Java version, also when the project doesn't set it
    val directives = (main.sources ++ test.sources).distinct.flatMap(f => readLines(os.Path(f))).map(_.trim)
    directives.collectFirst { case JvmDirective(version) => version }.foreach { v =>
      warnings += s"Left out `//> using jvm $v`: the project will use the Java that runs Deder. To use another one, set `javaHome` in deder.pkl"
    }
    if directives.exists(BuildInfoDirective.matches) then
      warnings += "Left out `//> using buildInfo`: Deder doesn't generate `scala.cli.build.BuildInfo`, see https://sake92.github.io/deder/howtos/coming-from-scala-cli.html"

    ScalaCliProject(
      id = ImportingUtils.sanitizeId(root.last.replaceAll("[^.a-zA-Z0-9_-]", "-")),
      exported = exported,
      deps = deps,
      compileOnlyDeps = main.compileOnlyDependencies.map(format).distinct,
      testDeps = testDeps,
      repositories = (main.resolvers ++ test.resolvers)
        .filterNot(r => r.startsWith("ivy:") || IgnoredResolvers.contains(r.stripSuffix("/")))
        .distinct,
      resources = resources,
      testResources = testResources,
      hasTests = testFiles.nonEmpty || testDeps.nonEmpty,
      moves = moves,
      warnings = warnings.result()
    )
  }

  /** Scala and Java sources in the project. Scripts (`.sc`), Markdown and files outside the project can't be built by
    * Deder: they are skipped with a warning.
    */
  private def sourceFiles(
      sources: Seq[String],
      root: os.Path,
      warnings: collection.mutable.Builder[String, Seq[String]]
  ): Seq[os.Path] =
    sources.map(os.Path(_)).distinct.filter { f =>
      if !f.startsWith(root) then { warnings += s"Skipped $f: it is outside the project"; false }
      else if f.ext != "scala" && f.ext != "java" then { warnings += s"Skipped ${f.relativeTo(root)}: Deder builds only .scala and .java files"; false }
      else true
    }

  /** Main code goes to `src/`, tests to `test/`, keeping their paths: `Foo.scala` → `src/Foo.scala`,
    * `src/a/Foo.test.scala` → `test/a/Foo.test.scala`, `src/test/scala/a/Foo.scala` → `test/a/Foo.scala` (unless two files
    * would get the same path). Files already in place stay, and so does a main file with only
    * directives (e.g. `project.scala`): Deder doesn't need it, and moving it would break relative paths in it.
    */
  def planMoves(root: os.Path, mainFiles: Seq[os.Path], testFiles: Seq[os.Path]): Seq[(os.Path, os.Path)] = {
    val mainDir = root / MainDir
    val testDir = root / TestDir
    val mainMoves = mainFiles.collect {
      case f if !f.startsWith(mainDir) && !onlyDirectives(f) => f -> mainDir / f.relativeTo(root).asSubPath
    }
    val testMoves = testFiles.collect {
      case f if !f.startsWith(testDir) =>
        val rel = if f.startsWith(mainDir) then f.relativeTo(mainDir) else f.relativeTo(root)
        (f, testDir / withoutTestDir(rel.asSubPath), testDir / rel.asSubPath)
    }
    val targetCounts = testMoves.groupMapReduce(_._2)(_ => 1)(_ + _)
    mainMoves ++ testMoves.map { (from, short, full) =>
      from -> (if targetCounts(short) > 1 || os.exists(short) then full else short)
    }
  }

  /** `a/Foo.scala` for `test/a/Foo.scala`, `test/scala/a/Foo.scala` and `test/java/a/Foo.scala`. */
  private def withoutTestDir(path: os.SubPath): os.SubPath =
    path.segments.toList match {
      case "test" :: ("scala" | "java") :: rest if rest.nonEmpty => os.SubPath(rest.toIndexedSeq)
      case "test" :: rest if rest.nonEmpty                       => os.SubPath(rest.toIndexedSeq)
      case _                                                     => path
    }

  private def readLines(f: os.Path): Seq[String] =
    if os.isFile(f) then os.read.lines(f) else Seq.empty

  private def hasDirectives(f: os.Path): Boolean = readLines(f).exists(_.trim.startsWith("//>"))

  /** Only `//> using` directives, comments and blank lines: no code. */
  def onlyDirectives(f: os.Path): Boolean = {
    val lines = readLines(f).map(_.trim)
    var inBlockComment = false
    lines.nonEmpty && lines.forall { l =>
      if inBlockComment then { if l.contains("*/") then inBlockComment = false; true }
      else if l.startsWith("/*") then { if !l.contains("*/") then inBlockComment = true; true }
      else l.isEmpty || l.startsWith("//")
    }
  }

  def scalaBinaryVersion(scalaVersion: String): String =
    if scalaVersion.startsWith("3.") then "3" else scalaVersion.split('.').take(2).mkString(".")

  /** `org::name:1.0` for `name_3`, `org::name::1.0` for `name_sjs1_3` or `name_native0.5_3`, `org:name:1.0` otherwise. */
  def formatDependency(d: ScalaCliDependency, scalaBinary: String): String = {
    val name = d.artifactId.name
    val full = d.artifactId.fullName
    if full == name then s"${d.groupId}:$name:${d.version}"
    else if full == s"${name}_$scalaBinary" then s"${d.groupId}::$name:${d.version}"
    else if full.matches(java.util.regex.Pattern.quote(name) + "_(sjs\\d+|native[\\d.]+)_" + java.util.regex.Pattern.quote(scalaBinary))
    then s"${d.groupId}::$name::${d.version}"
    else s"${d.groupId}:$full:${d.version}"
  }

  private def str(s: String) = PklStrings.literal(s)

  /** `name { ... }` amends the default listing, `name = new Listing { ... }` (`replace`) replaces it. */
  private def listing(name: String, values: Seq[String], indent: String, replace: Boolean = false): Option[String] =
    Option.when(values.nonEmpty || replace) {
      if values.isEmpty then s"$indent$name = new Listing {}"
      else {
        val header = if replace then s"$name = new Listing {" else s"$name {"
        (Seq(s"$indent$header") ++ values.map(v => s"$indent  ${str(v)}") ++ Seq(s"$indent}")).mkString("\n")
      }
    }

  def render(p: ScalaCliProject): String = {
    val e = p.exported
    val (moduleClass, platformProps) = e.platform.toLowerCase match {
      case "js"     => ("ScalaJsModule", e.scalaJsVersion.map(v => s"  scalaJsVersion = ${str(v)}").toSeq)
      case "native" => ("ScalaNativeModule", e.scalaNativeVersion.map(v => s"  scalaNativeVersion = ${str(v)}").toSeq)
      case _        => ("ScalaModule", Seq.empty)
    }
    val varName = "app"
    val mainProps = Seq(
      Some(s"  id = ${str(p.id)}"),
      Some("""  root = ".""""),
      Some(s"  scalaVersion = ${str(e.scalaVersion)}")
    ).flatten ++ platformProps ++ Seq(
      e.mainClass.map(c => s"  mainClass = ${str(c)}"),
      listing("scalacOptions", e.scopes.get("main").toSeq.flatMap(_.scalacOptions), "  "),
      // the default is "resources", replaced so it isn't added on top
      Option.when(p.resources != Seq("resources"))(listing("resources", p.resources, "  ", replace = true)).flatten,
      listing("deps", p.deps, "  "),
      listing("compileOnlyDeps", p.compileOnlyDeps, "  ")
    ).flatten
    val module = (Seq(s"local const $varName = new $moduleClass {") ++ mainProps ++ Seq("}")).mkString("\n")

    val testModule = Option.when(p.hasTests) {
      val props = Seq(
        Some(s"  id = ${str(p.id + "-test")}"),
        Some(s"""  sources = new Listing { ${str(TestDir)} }"""),
        listing("resources", p.testResources, "  ", replace = true),
        Some(s"  moduleDeps { $varName }"),
        listing("deps", p.testDeps, "  ")
      ).flatten
      (Seq(s"local const ${varName}Test = ($varName.asTest()) {") ++ props ++ Seq("}")).mkString("\n")
    }

    val header = DederPklRenderer.Amends
    val repos = Option.when(p.repositories.nonEmpty) {
      (Seq("repositories {") ++ p.repositories.map(r => s"  new MavenRepository { url = ${str(r)} }") ++ Seq("}"))
        .mkString("\n")
    }
    val modules = (Seq("modules {", s"  $varName") ++ testModule.map(_ => s"  ${varName}Test").toSeq ++ Seq("}"))
      .mkString("\n")
    (Seq(header) ++ repos ++ Seq(module) ++ testModule ++ Seq(modules)).mkString("", "\n\n", "\n")
  }
}
