package ba.sake.deder.importing.maven

import java.util.regex.Pattern
import scala.collection.mutable
import scala.util.matching.Regex
import org.codehaus.plexus.util.xml.Xpp3Dom
import ba.sake.deder.importing.common.{DeveloperDef, ImportingUtils, LicenseDef, PublishInfo, ScmDef}

/** A Deder build made from Maven projects: one main + test module pair per Maven module. */
case class MavenBuild(
    modules: Seq[MavenModuleDef],
    repositories: Seq[String]
)

case class MavenModuleDef(
    varName: String,
    id: String,
    root: String,
    scalaVersion: Option[String],
    javaVersion: Option[String],
    testJavaVersion: Option[String], // when it differs from javaVersion
    javacOptions: Seq[String],
    multiReleaseSources: Seq[MavenMultiReleaseSources],
    scalacOptions: Seq[String],
    bomDeps: Seq[String],
    forcedVersions: Seq[String],
    deps: Seq[String],
    compileOnlyDeps: Seq[String],
    annotationProcessorDeps: Seq[String],
    annotationProcessorModuleDeps: Seq[String],
    testJavacOptions: Seq[String], // in addition to javacOptions
    jars: Seq[String],
    moduleDeps: Seq[String],
    testDeps: Seq[String],
    testAnnotationProcessorDeps: Seq[String],
    testAnnotationProcessorModuleDeps: Seq[String],
    testModuleDeps: Seq[String],
    serialTests: Boolean,
    testJvmOptions: Seq[String],
    testEnv: Seq[(String, String)],
    extraSources: Seq[String],
    extraTestSources: Seq[String],
    extraResources: Seq[String],
    extraTestResources: Seq[String],
    mainClass: Option[String],
    publish: Option[MavenPublish]
)

/** An execution of the compiler plugin with `multiReleaseOutput`. */
case class MavenMultiReleaseSources(javaVersion: String, sources: Seq[String], javacOptions: Seq[String])

case class MavenPublish(info: PublishInfo, repository: Option[MavenPublishRepo])
case class MavenPublishRepo(id: String, url: String)

/** Maps Maven projects to Deder modules. Collects warnings for what it can't map. */
class MavenProjectAnalyzer(projectRoot: os.Path) {
  import MavenProjectAnalyzer.*

  private val warningsBuilder = Seq.newBuilder[String]

  // `${name}` or `@name@`
  private val Placeholder = """\$\{([\w.-]+)}|@([\w.-]+)@""".r
  private var depsMapped = 0
  private var depsFiltered = 0
  private var depsSkipped = 0

  def warnings: Seq[String] = warningsBuilder.result().distinct
  def dependenciesMapped: Int = depsMapped
  def dependenciesFiltered: Int = depsFiltered
  def dependenciesSkipped: Int = depsSkipped

  private def warn(msg: String): Unit = warningsBuilder += msg

  // the modules by argument: usually all of them get it from the parent POM
  private val skippedTestArgs = mutable.ArrayBuffer.empty[(String, String)]

  /** @param readBom
    *   reads a BOM (`org:name:version`) from a repository, if possible
    */
  def analyze(projects: Seq[PomProject], readBom: String => Option[MavenBom] = _ => None): MavenBuild = {
    val modules = projects.filter { p =>
      if p.packaging == "pom" then false
      else if p.baseDir.forall(!_.startsWith(projectRoot)) then {
        warn(s"Skipping '${p.artifactId}': its directory is outside the project root")
        false
      } else true
    }
    val varNames = uniqueVarNames(modules.map(_.artifactId))
    val ids = uniqueIds(modules)
    val reactor: Map[(String, String), String] =
      modules.zip(varNames).map((p, v) => (p.groupId, p.artifactId) -> v).toMap

    val bomFinder = new BomFinder(projects)
    val bomsOf = modules.map(bomFinder.find)
    val boms = bomsOf.flatten.distinct.flatMap(readBom).map(b => b.coordinate -> b).toMap
    val managed = modules.zip(bomsOf).map((p, coordinates) => ManagedVersions.of(p, coordinates.flatMap(boms.get)))

    // for all modules: such builds often also use newer APIs, after checking that they exist
    val buildNeedsSourceAndTarget = modules.exists(usesHiddenPackages)
    val localIds = projects.map(p => (p.groupId, p.artifactId)).toSet
    val moduleDefs = modules.zip(managed).zip(varNames).zip(ids).map { case (((p, m), varName), id) =>
      val forced = forcedLibraries(p, m, modules.zip(managed)).filterNot(localIds.contains)
      analyzeModule(p, varName, id, reactor, m, forcedVersions(p, m, forced), buildNeedsSourceAndTarget)
    }
    val repositories = projects
      .flatMap(_.repositories)
      .filterNot(r => r.id == "central" || CentralUrls.contains(r.url.stripSuffix("/")))
      .map(_.url)
      .distinct
    warnIntegrationTests(modules)
    skippedTestArgs.distinct.groupMap(_._1)(_._2).toSeq.sortBy(_._1).foreach { (arg, ids) =>
      val where = if ids.size > 3 then s"${ids.size} modules" else ids.mkString(", ")
      warn(s"Skipped $arg in the argLine of maven-surefire-plugin ($where): can't resolve it. Tests could need it, see `jvmOptions`.")
    }
    MavenBuild(moduleDefs, repositories)
  }

  /** The libraries whose version the module has to force. In Deder a module also gets the forced versions of the
    * modules it depends on, so where it uses another version than them, it has to force its own.
    */
  private def forcedLibraries(
      p: PomProject,
      managed: ManagedVersions,
      modules: Seq[(PomProject, ManagedVersions)]
  ): Seq[(String, String)] = {
    val byId = modules.map((p, m) => (p.groupId, p.artifactId) -> (p, m)).toMap
    val dependsOn = scala.collection.mutable.LinkedHashSet.empty[(String, String)]
    def visit(p: PomProject): Unit = p.dependencies.map(d => (d.groupId, d.artifactId)).foreach { id =>
      byId.get(id).foreach((dep, _) => if dependsOn.add(id) then visit(dep))
    }
    visit(p)
    val overridden = dependsOn.toSeq.map(byId(_)._2).flatMap { m =>
      m.forced.filter(lib => managed.versions.get(lib).exists(_ != m.versions(lib)))
    }
    (managed.forced ++ overridden).distinct
  }

  private def forcedVersions(p: PomProject, managed: ManagedVersions, libraries: Seq[(String, String)]): Seq[String] = {
    val scalaVersion = detectScalaVersion(p)
    val direct = p.dependencies.map(d => (d.groupId, d.artifactId)).toSet
    libraries.flatMap { (org, name) =>
      val version = managed.versions((org, name))
      val entries = p.managedDependencies.filter(d => d.groupId == org && d.artifactId == name)
      if scalaVersion.isDefined && isScalaLibrary(org, name) then None // from scalaVersion
      else if version.startsWith("[") || version.startsWith("(") then {
        warn(s"Skipped the managed version of $org:$name: version ranges like $version can't be forced")
        None
      } else {
        if entries.exists(_.exclusions.nonEmpty) && !direct.contains((org, name)) then
          warn(
            s"Only the version of $org:$name is imported from dependencyManagement, without its exclusions: " +
              "they matter if another library brings it in"
          )
        Some(s"${coordinate(org, name, scalaVersion.map(scalaBinaryVersion))}:$version")
      }
    }
  }

  private def analyzeModule(
      p: PomProject,
      varName: String,
      id: String,
      reactor: Map[(String, String), String],
      managed: ManagedVersions,
      forcedVersions: Seq[String],
      buildNeedsSourceAndTarget: Boolean
  ): MavenModuleDef = {
    val base = p.baseDir.get
    val root = base.relativeTo(projectRoot).toString match {
      case "" => "."
      case r  => r
    }
    val buildDir = p.buildDirectory.map(os.Path(_))
    val scalaVersion = detectScalaVersion(p)
    val scalaBinary = scalaVersion.map(scalaBinaryVersion)
    val isScalaLib = (d: PomDependency) =>
      scalaVersion.isDefined && isScalaLibrary(d.groupId, d.artifactId)

    val deps = Seq.newBuilder[String]
    val compileOnlyDeps = Seq.newBuilder[String]
    val testDeps = Seq.newBuilder[String]
    val classpathProcessors = Seq.newBuilder[String]
    val testClasspathProcessors = Seq.newBuilder[String]
    val jars = Seq.newBuilder[String]
    val moduleDeps = Seq.newBuilder[String]
    val testModuleDeps = Seq.newBuilder[String]

    p.dependencies.foreach { d =>
      val reactorVar = reactor.get((d.groupId, d.artifactId))
      val isTestJar = d.tpe == "test-jar" || d.classifier.contains("tests")
      reactorVar match {
        case Some(target) =>
          val ref = if isTestJar then s"$target.test" else s"$target.main"
          if d.scope == "test" || isTestJar then testModuleDeps += ref
          else moduleDeps += ref
        case None if isScalaLib(d) =>
          depsFiltered += 1
        case None if d.scope == "system" =>
          d.systemPath.map(os.Path(_)) match {
            case Some(jar) if jar.startsWith(base) =>
              jars += jar.relativeTo(base).toString
              depsMapped += 1
            case _ =>
              depsSkipped += 1
              warn(s"${p.artifactId}: skipped system dependency ${coords(d)}: its JAR is not inside the module")
          }
        case None if d.scope == "import" || d.tpe == "pom" =>
          depsSkipped += 1
          warn(s"${p.artifactId}: skipped POM dependency ${coords(d)}")
        case None =>
          formatDependency(d, scalaBinary, withVersion = !managed.providedByBom(d)) match {
            case None =>
              depsSkipped += 1
              warn(s"${p.artifactId}: skipped dependency ${coords(d)}: no version")
            case Some(formatted) =>
              depsMapped += 1
              val isProcessor = ImportingUtils.isAnnotationProcessor(d.groupId, d.artifactId)
              if isProcessor then
                if d.scope == "test" then testClasspathProcessors += formatted
                else if d.scope != "runtime" then classpathProcessors += formatted
              d.scope match {
                case "provided" =>
                  compileOnlyDeps += formatted
                  // on the test classpath in Maven, but Deder's compileOnlyDeps are only there when compiling
                  if !isProcessor then testDeps += formatted
                case "test"     => testDeps += formatted
                case _          => deps += formatted // compile, runtime
              }
          }
      }
    }

    val testDepsSeq = testDeps.result()
    val testFrameworkDeps = testFrameworkInterfaces(p, base)
    if p.dependencies.exists(d => d.scope == "test" && d.groupId == "org.testng") then
      warn(s"${p.artifactId}: TestNG tests are not supported by Deder, they won't run")

    val compiler = compilerPlugin(p)
    val (mainCompiler, testCompiler) = (compiler.map(_.forGoal("compile")), compiler.map(_.forGoal("testCompile")))
    val javaVersion = detectJavaVersion(p)
    val keepsSourceAndTarget = buildNeedsSourceAndTarget && !usesRelease(p)
    val mainJavacOptions = mainCompiler.toSeq.flatMap(javacOptions) ++
      javaVersion.filter(_ => keepsSourceAndTarget).toSeq.flatMap(v => Seq("-source", v, "-target", v))
    val (multiReleaseExecutions, multiReleaseSources) =
      findMultiReleaseSources(p, base, buildDir, mainJavacOptions).unzip
    warnAdditionalExecutions(p, except = multiReleaseExecutions.toSet ++ moduleInfoExecutions(p).map(_.id))
    val scalaPlugin = p.plugins.find(_.artifactId == "scala-maven-plugin")

    val (extraSources, extraTestSources) = {
      val standardMain =
        if scalaVersion.isDefined then Set(base / "src/main/scala", base / "src/main/java") else Set(base / "src/main/java")
      val standardTest =
        if scalaVersion.isDefined then Set(base / "src/test/scala", base / "src/test/java") else Set(base / "src/test/java")
      val helper = p.plugin("build-helper-maven-plugin")
      def helperDirs(goal: String) =
        helper.toSeq.flatMap(_.goalConfigElements(goal, "sources", "source")).flatMap(PomDom.text)
      val helperMain = helperDirs("add-source")
      val helperTest = helperDirs("add-test-source")
      (
        extraDirs(p.sourceDirectory.toSeq ++ helperMain, base, buildDir, standardMain),
        extraDirs(p.testSourceDirectory.toSeq ++ helperTest, base, buildDir, standardTest)
      )
    }

    def configuredProcessorsOf(plugin: Option[PomPlugin]) = {
      val paths = plugin.toSeq.flatMap(_.configElements("annotationProcessorPaths", "path"))
      val (modules, external) = paths.partitionMap(path => reactor.get(processorId(path)).toLeft(path))
      (modules.distinct, external.flatMap(annotationProcessor(p, _, managed)).distinct)
    }
    val (processorModules, configuredProcessors) = configuredProcessorsOf(mainCompiler)
    val (testProcessorModules, configuredTestProcessors) = configuredProcessorsOf(testCompiler)
    // javac doesn't look for processors on the classpath when annotationProcessorPaths are set
    val (mainProcessors, testProcessors) =
      if configuredProcessors.nonEmpty || processorModules.nonEmpty then
        (configuredProcessors, configuredTestProcessors.diff(configuredProcessors))
      else if configuredTestProcessors.nonEmpty || testProcessorModules.nonEmpty then
        (classpathProcessors.result(), configuredTestProcessors.diff(classpathProcessors.result()))
      else (classpathProcessors.result(), testClasspathProcessors.result())
    compiler.foreach(warnSourceFilters(p, _))
    warnJarFilters(p)
    warnKotlin(p, base)
    warnBuildSteps(p)
    warnExcludedTests(p, base)
    warnFilteredResources(p, base)
    warnRelocations(p)

    MavenModuleDef(
      varName = varName,
      id = id,
      root = root,
      scalaVersion = scalaVersion,
      javaVersion = javaVersion.filterNot(_ => keepsSourceAndTarget),
      testJavaVersion = detectTestJavaVersion(p).filterNot(javaVersion.contains),
      javacOptions = mainJavacOptions,
      multiReleaseSources = multiReleaseSources,
      scalacOptions = scalaPlugin.toSeq.flatMap(pl => pl.configTexts("args", "arg") ++ pl.configTexts("addScalacArgs")),
      bomDeps = managed.boms.map(_.coordinate),
      forcedVersions = forcedVersions,
      deps = deps.result().distinct,
      compileOnlyDeps = compileOnlyDeps.result().distinct,
      annotationProcessorDeps = mainProcessors.distinct,
      annotationProcessorModuleDeps = processorModules.map(v => s"$v.main"),
      testJavacOptions = testCompiler.toSeq.flatMap(javacOptions).diff(mainJavacOptions),
      jars = jars.result().distinct,
      moduleDeps = moduleDeps.result().distinct,
      testDeps = (testDepsSeq ++ testFrameworkDeps).distinct,
      testAnnotationProcessorDeps = testProcessors.distinct,
      testAnnotationProcessorModuleDeps = testProcessorModules.diff(processorModules).map(v => s"$v.main"),
      testModuleDeps = testModuleDeps.result().distinct,
      // Surefire runs test classes one after another unless `parallel` is set; many Maven test suites rely on that
      serialTests = p.dependencies.exists(_.scope == "test") && surefirePlugin(p).flatMap(_.configText("parallel")).isEmpty,
      testJvmOptions = surefireJvmOptions(p, base),
      testEnv = surefireEnv(p),
      extraSources = extraSources,
      extraTestSources = extraTestSources,
      extraResources = extraDirs(p.resources, base, buildDir, Set(base / "src/main/resources")),
      extraTestResources = extraDirs(p.testResources, base, buildDir, Set(base / "src/test/resources")),
      mainClass = detectMainClass(p),
      publish = detectPublish(p)
    )
  }

  /** Directories that the Maven layout doesn't cover, relative to the module root. Generated ones (under `target/`)
    * are left out. They can be outside of the module, e.g. `../src/main/java`, but not of the project.
    */
  private def extraDirs(
      dirs: Seq[String],
      base: os.Path,
      buildDir: Option[os.Path],
      standard: Set[os.Path]
  ): Seq[String] =
    dirs
      .map(d => if d.startsWith("/") || d.matches("^[A-Za-z]:.*") then os.Path(d) else base / os.RelPath(d))
      .filterNot(standard.contains)
      .filterNot(d => buildDir.exists(d.startsWith))
      .filter(_.startsWith(projectRoot))
      .filterNot(base.startsWith) // the module root itself, or a parent: usually for a few files (LICENSE..)
      .map(_.relativeTo(base).toString)
      .distinct

  private def detectScalaVersion(p: PomProject): Option[String] = {
    def depVersion(pred: PomDependency => Boolean) =
      p.dependencies.find(d => d.groupId == "org.scala-lang" && pred(d)).flatMap(_.version)
    depVersion(_.artifactId.startsWith("scala3-library"))
      .orElse(depVersion(_.artifactId == "scala-library"))
      .orElse(p.plugins.find(_.artifactId == "scala-maven-plugin").flatMap(_.configText("scalaVersion")))
      .filterNot(_.contains("${"))
  }

  private def detectJavaVersion(p: PomProject): Option[String] = {
    val configs = compilerPlugin(p).toSeq.flatMap { pl =>
      pl.configuration.toSeq ++ pl.executions.filterNot(_.goals.contains("testCompile")).flatMap(_.configuration)
    }
    findJavaVersion(configs, Seq("release", "target", "source"), p)
  }

  private def usesRelease(p: PomProject): Boolean =
    findJavaVersion(compilerPlugin(p).toSeq.flatMap(_.configurations), Seq("release"), p).isDefined

  /** Whether the code uses packages of the JDK that `javac --release 8` hides, but `-source 8 -target 8` doesn't. */
  private def usesHiddenPackages(p: PomProject): Boolean =
    !usesRelease(p) && detectJavaVersion(p).flatMap(_.toIntOption).exists(_ <= 8) &&
      p.sourceDirectory.map(os.Path(_)).filter(os.exists).exists { dir =>
        os.walk.stream(dir).filter(f => f.ext == "java" && os.isFile(f)).exists(f => HiddenPackages.findFirstIn(os.read(f)).isDefined)
      }

  private def detectTestJavaVersion(p: PomProject): Option[String] = {
    val compiler = compilerPlugin(p).toSeq
    val testExecutions = compiler.flatMap(_.executions).filter(_.goals.contains("testCompile")).flatMap(_.configuration)
    findJavaVersion(testExecutions, Seq("testRelease", "release", "testTarget", "target"), p, withProperties = false)
      .orElse(findJavaVersion(compiler.flatMap(_.configuration), Seq("testRelease", "testTarget"), p))
  }

  private def findJavaVersion(
      configs: Seq[Xpp3Dom],
      keys: Seq[String],
      p: PomProject,
      withProperties: Boolean = true
  ): Option[String] = {
    val fromPlugin = keys.flatMap(k => configs.flatMap(c => PomDom.childText(c, k)))
    val fromProps = if withProperties then keys.flatMap(k => p.properties.get(s"maven.compiler.$k")) else Seq.empty
    // javac's --release takes 8, not 1.8
    (fromPlugin ++ fromProps).find(v => v.nonEmpty && !v.contains("${")).map(_.stripPrefix("1."))
  }

  private def javacOptions(compiler: PomPlugin): Seq[String] = {
    val args = compiler.configTexts("compilerArgs", "arg")
    val single = compiler.configText("compilerArgument").toSeq
    val parameters = Option.when(compiler.configText("parameters").contains("true"))("-parameters")
    // `-J` options are for a separate javac process, see MavenJvmConfig. Deder passes all sources, not `-sourcepath`.
    val sourcePath = args.zip(args.drop(1)).collect { case ("-sourcepath", path) => path }
    (args ++ single ++ parameters).distinct
      .filterNot(o => o.startsWith("-J") || o == "-sourcepath" || sourcePath.contains(o))
  }

  /** Executions that add the `module-info.class` for Java 9, after everything is compiled for an older version. Deder does
    * that itself. They can also compile the other main sources again.
    */
  private def moduleInfoExecutions(p: PomProject): Seq[PomExecution] = {
    val mainDir = p.sourceDirectory.filter(d => os.exists(os.Path(d) / "module-info.java"))
    p.plugin("maven-compiler-plugin").toSeq.flatMap(_.additionalExecutions("compile")).filter { execution =>
      mainDir.exists { dir =>
        def texts(path: String*) = execution.configuration.toSeq.flatMap(PomDom.pathAll(_, path)).flatMap(PomDom.text)
        val sources = texts("compileSourceRoots", "compileSourceRoot")
        (sources.isEmpty || sources == Seq(dir)) &&
        (sources.nonEmpty || texts("includes", "include").exists(_.endsWith("module-info.java")))
      }
    }
  }

  /** Executions of the compiler plugin for a multi-release JAR, by id, with what they compile. */
  private def findMultiReleaseSources(
      p: PomProject,
      base: os.Path,
      buildDir: Option[os.Path],
      mainJavacOptions: Seq[String]
  ): Seq[(String, MavenMultiReleaseSources)] =
    for
      plugin <- p.plugin("maven-compiler-plugin").toSeq
      execution <- plugin.additionalExecutions("compile")
      if !execution.phase.contains("none") && execution.isMultiRelease && !moduleInfoExecutions(p).contains(execution)
      config <- execution.configuration
      release <- PomDom.childText(config, "release")
      if release.toIntOption.exists(_ >= 9)
      // the execution as the only one, to read it like the main configuration
      executionPlugin = plugin.copy(configuration = None, executions = Seq(execution))
      sources = extraDirs(
        executionPlugin.configTexts("compileSourceRoots", "compileSourceRoot"),
        base,
        buildDir,
        standard = Set.empty
      )
      if sources.nonEmpty
    yield execution.id -> MavenMultiReleaseSources(
      release,
      sources,
      javacOptions(executionPlugin).diff(mainJavacOptions) // the effective POM merges in the plugin's configuration
    )

  /** Deder compiles all sources in the source directories. */
  private def warnSourceFilters(p: PomProject, compiler: PomPlugin): Unit =
    Seq("includes", "excludes", "testIncludes", "testExcludes")
      .foreach { listName =>
        val patterns = compiler
          .configElements(listName)
          .flatMap(_.getChildren) // Maven takes any element name in a list, e.g. `<testExcludes><exclude>`
          .flatMap(PomDom.text)
          .distinct
          .filterNot(p => p.endsWith("package-info.java") || p.endsWith("module-info.java"))
        if patterns.nonEmpty then
          warn(
            s"${p.artifactId}: ignored $listName of maven-compiler-plugin (${patterns.mkString(", ")}): " +
              "Deder compiles all files in the source directories"
          )
      }

  /** What goes into the module's JAR, not into others that the plugin makes, which have a classifier. */
  private def mainJarConfigurations(p: PomProject): Seq[Xpp3Dom] =
    p.plugin("maven-jar-plugin").toSeq.flatMap { plugin =>
      plugin.configuration.toSeq ++ plugin.executions
        .filter(e => !e.phase.contains("none") && !e.goals.contains("test-jar"))
        .flatMap(_.configuration)
        .filter(PomDom.childText(_, "classifier").isEmpty)
    }

  private def warnJarFilters(p: PomProject): Unit =
    Seq("includes" -> "include", "excludes" -> "exclude").foreach { (listName, elementName) =>
      val patterns = mainJarConfigurations(p).flatMap(PomDom.pathAll(_, Seq(listName, elementName))).flatMap(PomDom.text).distinct
      if patterns.nonEmpty then
        warn(s"${p.artifactId}: ignored $listName of maven-jar-plugin (${patterns.mkString(", ")}): Deder puts all classes in the JAR")
    }

  private def warnKotlin(p: PomProject, base: os.Path): Unit = {
    val dirs = Seq(base / "src/main", base / "src/test") ++ (p.sourceDirectory ++ p.testSourceDirectory).map(os.Path(_, base))
    if dirs.distinct.exists(d => os.exists(d) && os.walk.stream(d).exists(_.ext == "kt")) then
      warn(s"${p.artifactId}: left out Kotlin sources: Deder compiles only Java and Scala")
  }

  /** Programs and scripts that Maven runs in a phase. What they generate before compiling is copied, see
    * [[MavenGeneratedSources]].
    */
  private def warnBuildSteps(p: PomProject): Unit =
    for
      artifactId <- Seq("exec-maven-plugin", "maven-antrun-plugin")
      execution <- p.plugin(artifactId).toSeq.flatMap(_.executions)
      phase <- execution.phase
      if BuildStepPhases(phase)
    do warn(s"${p.artifactId}: skipped execution '${execution.id}' of $artifactId, which Maven runs in the phase $phase")

  /** Test classes that Surefire leaves out, by `excludes` or because their names don't match `includes`. Only patterns that
    * match some tests: many parent POMs have others too.
    */
  private def warnExcludedTests(p: PomProject, base: os.Path): Unit = {
    val surefire = surefirePlugin(p)
    val dir = p.testSourceDirectory.fold(base / "src/test/java")(os.Path(_, base))
    def matcher(pattern: String) = {
      val withoutExtension = pattern.replaceAll("\\.(java|class)$", "")
      // a pattern without a directory matches in all of them
      val inAnyDir = if withoutExtension.contains("/") then withoutExtension else s"**/$withoutExtension"
      val glob = if inAnyDir.endsWith("/**") then s"$inAnyDir/*" else inAnyDir
      java.util.regex.Pattern.compile(
        glob.split("(?<=\\*\\*/)|(?=\\*\\*/)").map {
          case "**/" => "(.*/)?"
          case part  => part.split("\\*", -1).map(java.util.regex.Pattern.quote).mkString("[^/]*")
        }.mkString
      )
    }
    def patterns(path: String*) = surefire.toSeq.flatMap(_.configTexts(path*))
    val excludes = patterns("excludes", "exclude").filterNot(_.startsWith("%")).map(matcher)
    val includePatterns = patterns("includes", "include")
    // regexes (`%regex[...]`) aren't supported
    val includes =
      if includePatterns.exists(_.startsWith("%")) then Seq.empty
      else (if includePatterns.isEmpty then DefaultTestIncludes else includePatterns).map(matcher)
    val hasFailsafe = p.plugin("maven-failsafe-plugin").nonEmpty // see warnIntegrationTests
    val testFiles =
      if !os.exists(dir) then Seq.empty
      else
        os.walk(dir)
          .filter(f => Set("java", "scala").contains(f.ext) && os.isFile(f) && !f.last.startsWith("Abstract"))
          .map(f => f.subRelativeTo(dir).toString.stripSuffix(s".${f.ext}") -> f)
          .sortBy(_._1)
    val (excluded, others) = testFiles.partition((path, _) => excludes.exists(_.matcher(path).matches))
    val notIncluded = others.filter { (path, file) =>
      includes.nonEmpty && !includes.exists(_.matcher(path).matches) && !(hasFailsafe && path.endsWith("IT")) && hasTests(file)
    }
    def warnLeftOut(files: Seq[(String, os.Path)], reason: String) =
      if files.nonEmpty then {
        val classes = files.map(_._1.replace('/', '.'))
        val names = classes.take(3).mkString(", ") + (if classes.size > 3 then s" and ${classes.size - 3} more" else "")
        warn(
          s"${p.artifactId}: maven-surefire-plugin $reason $names, but Deder's `test` runs them. " +
            s"To leave them out: deder exec -t test % ${classes.take(3).map(c => s"'~$c'").mkString(" ")}" +
            (if classes.size > 3 then " ..." else "")
        )
      }
    warnLeftOut(excluded, "excludes")
    warnLeftOut(notIncluded, "skips, because of their names,")
    for
      (name, option) <- Seq("groups" -> "--include-tags", "excludedGroups" -> "--exclude-tags")
      // they can also be set as properties
      value <- surefire.flatMap(_.configText(name)).orElse(p.properties.get(name).map(_.trim).filter(_.nonEmpty))
    do {
      val tags = value.split(",").map(_.trim).toSeq
      // JUnit 4 has classes instead of tags, and JUnit 5 also allows expressions
      val hint =
        if tags.forall(_.matches("[\\w-]+")) then s"To do the same: deder exec -t test -- -- $option=${tags.mkString(",")}"
        else "To select tests by tags, see https://sake92.github.io/deder/reference/testing.html#framework-arguments"
      warn(s"${p.artifactId}: ignored $name of maven-surefire-plugin ($value). $hint")
    }
  }

  /** Whether the file has a class with JUnit or TestNG tests that isn't abstract. */
  private def hasTests(file: os.Path): Boolean = {
    val content = os.read(file, "ISO-8859-1")
    TestAnnotation.findFirstIn(content).nonEmpty && !content.contains(s"abstract class ${file.baseName}")
  }

  /** Files in which Maven replaces e.g. `${project.version}`. Other placeholders are for the app, e.g. Spring's. */
  private def warnFilteredResources(p: PomProject, base: os.Path): Unit = {
    def isMavenProperty(name: String) =
      name.startsWith("project.") || name.startsWith("maven.") || p.properties.contains(name)
    val files = for
      dir <- p.filteredResources.map(os.Path(_, base))
      if os.isDir(dir)
      file <- os.walk(dir).sorted
      if os.isFile(file) && os.size(file) < 1024 * 1024
      content = os.read(file, "ISO-8859-1") // can decode binary files too
      if Placeholder.findAllMatchIn(content).exists(m => isMavenProperty(Option(m.group(1)).getOrElse(m.group(2))))
    yield file.relativeTo(base).toString
    if files.nonEmpty then
      warn(
        s"${p.artifactId}: Maven fills in placeholders like `$${project.version}` in ${files.mkString(", ")}, Deder doesn't. " +
          "Write the values there, or generate the files, e.g. with https://sake92.github.io/deder-plugins/plugins/build-info.html"
      )
  }

  private def warnRelocations(p: PomProject): Unit = {
    val rules = p.plugin("maven-shade-plugin").toSeq.flatMap(_.configElements("relocations", "relocation")).flatMap { r =>
      for
        from <- PomDom.childText(r, "pattern")
        to = PomDom.childText(r, "shadedPattern").getOrElse(s"hidden.$from")
      yield s"`rule $from.** $to.@1`"
    }.distinct
    if rules.nonEmpty then
      warn(
        s"${p.artifactId}: ignored relocations of maven-shade-plugin. To have them in the `assembly` JAR, " +
          s"set `shadeRulesFile` to a file with ${rules.mkString(", ")}"
      )
  }

  /** `test` runs all test classes, Maven's leaves integration tests to Failsafe. */
  private def warnIntegrationTests(projects: Seq[PomProject]): Unit = {
    val ids = for
      p <- projects
      plugin <- p.plugin("maven-failsafe-plugin")
      if plugin.executions.exists(e => e.goals.contains("integration-test") && !e.phase.contains("none"))
      base <- p.baseDir
      if os.exists(base / "src/test") && os.walk.stream(base / "src/test").exists(_.last.matches(".*IT\\.(java|scala)"))
    yield p.artifactId
    if ids.nonEmpty then
      warn(
        s"The `test` task also runs the integration tests (`*IT`) of ${ids.mkString(", ")}. " +
          "To leave them out, like `mvn test`: deder exec -t test % '~%IT'"
      )
  }

  private def processorId(path: Xpp3Dom): (String, String) =
    (PomDom.childText(path, "groupId").getOrElse(""), PomDom.childText(path, "artifactId").getOrElse(""))

  private def annotationProcessor(p: PomProject, path: Xpp3Dom, managed: ManagedVersions): Option[String] = {
    val (g, a) = processorId(path)
    def managedDep = p.managedDependencies.find(d => d.groupId == g && d.artifactId == a)
    PomDom.childText(path, "version").orElse(managedDep.flatMap(_.version)) match {
      case Some(_) if PomDom.childText(path, "version").isEmpty && managedDep.exists(managed.providedByBom) =>
        Some(s"$g:$a")
      case Some(version) => Some(s"$g:$a:$version")
      case None =>
        warn(s"${p.artifactId}: skipped annotation processor $g:$a: no version")
        None
    }
  }

  private def compilerPlugin(p: PomProject): Option[PomPlugin] =
    p.plugin("maven-compiler-plugin").map(_.withoutAdditionalExecutions("compile", "testCompile"))

  private def surefirePlugin(p: PomProject): Option[PomPlugin] =
    p.plugin("maven-surefire-plugin").map(_.withoutAdditionalExecutions("test"))

  /** Deder compiles and tests a module once. */
  private def warnAdditionalExecutions(p: PomProject, except: Set[String]): Unit =
    for
      (artifactId, goal) <- Seq(
        "maven-compiler-plugin" -> "compile",
        "maven-compiler-plugin" -> "testCompile",
        "maven-surefire-plugin" -> "test"
      )
      plugin <- p.plugin(artifactId)
      execution <- plugin.additionalExecutions(goal)
      if !execution.phase.contains("none") && !(goal == "compile" && except.contains(execution.id))
    do warn(s"${p.artifactId}: skipped execution '${execution.id}' of $artifactId: Deder runs only the default one")

  /** Surefire's `argLine`, from its configuration or the `argLine` property it reads by default, and its
    * `systemPropertyVariables`. Placeholders left for other plugins to fill in (e.g. JaCoCo's `@{argLine}`) are dropped.
    */
  private def surefireJvmOptions(p: PomProject, base: os.Path): Seq[String] = {
    val surefire = surefirePlugin(p)
    val (unresolvedArgs, args) = surefire
      .flatMap(_.configText("argLine"))
      .orElse(p.properties.get("argLine"))
      .toSeq
      .flatMap(splitArgs)
      .filterNot(_.contains("@{"))
      .partition(_.contains("${"))
    skippedTestArgs ++= unresolvedArgs.map(_ -> p.artifactId)
    val (unresolved, properties) = surefire.toSeq
      .flatMap(_.configElements("systemPropertyVariables"))
      .flatMap(_.getChildren)
      .distinctBy(_.getName)
      .map(e => e.getName -> PomDom.text(e).getOrElse(""))
      .partition(_._2.contains("${"))
    unresolved.foreach { (name, value) =>
      warn(s"${p.artifactId}: skipped system property $name of maven-surefire-plugin: can't resolve $value")
    }
    (TestModuleOptions.forClasspath(args) ++ properties.map((name, value) => s"-D$name=$value")).map(relativePaths(_, base))
  }

  private def surefireEnv(p: PomProject): Seq[(String, String)] = {
    val (unresolved, variables) = surefirePlugin(p).toSeq
      .flatMap(_.configElements("environmentVariables"))
      .flatMap(_.getChildren)
      .distinctBy(_.getName)
      .map(e => e.getName -> PomDom.text(e).getOrElse(""))
      .partition(_._2.contains("${"))
    unresolved.foreach { (name, value) =>
      warn(s"${p.artifactId}: skipped environment variable $name of maven-surefire-plugin: can't resolve $value")
    }
    variables
  }

  /** The effective POM has absolute paths. Tests start in the root of their module, so make those inside the project
    * relative to it, to work on other machines too.
    */
  private def relativePaths(arg: String, base: os.Path): String = {
    val pathInProject = (Pattern.quote(projectRoot.toString) + """([/\\][^:;,="']*)?(?=$|[:;,="'])""").r
    pathInProject.replaceAllIn(
      arg,
      m => {
        val relative = os.Path(m.matched).relativeTo(base).toString
        Regex.quoteReplacement(if relative.isEmpty then "." else relative)
      }
    )
  }

  /** The module's own main class. Executions of `exec-maven-plugin` in a phase run tools of the build. */
  private def detectMainClass(p: PomProject): Option[String] = {
    def configurations(artifactId: String) = artifactId match {
      case "maven-jar-plugin"  => mainJarConfigurations(p)
      case "exec-maven-plugin" =>
        p.plugin(artifactId).filter(_.executions.forall(_.phase.isEmpty)).toSeq.flatMap(_.configurations)
      case _ => p.plugin(artifactId).toSeq.flatMap(_.configurations)
    }
    MainClassPlugins.iterator
      .flatMap(configurations(_).flatMap(PomDom.descendants(_, "mainClass")).flatMap(PomDom.text).headOption)
      .find(!_.contains("${"))
      .orElse(p.properties.get("exec.mainClass"))
  }

  private def detectPublish(p: PomProject): Option[MavenPublish] = {
    val deploySkipped = p.properties.get("maven.deploy.skip").contains("true") ||
      p.plugin("maven-deploy-plugin").flatMap(_.configText("skip")).contains("true")
    Option.when(!deploySkipped && (p.licenses.nonEmpty || p.distributionRepository.isDefined)) {
      val developers = p.developers.flatMap(d => DeveloperDef.of(d.id, d.name, d.email))
      val licenses = p.licenses.flatMap {
        case PomLicense(Some(name), Some(url)) => Some(LicenseDef(name, url))
        case l =>
          warn(s"${p.artifactId}: skipped license ${l.name.getOrElse("?")}: Deder needs a name and a URL")
          None
      }
      val scm = p.scm.flatMap(s =>
        (s.url, s.connection) match {
          case (Some(url), Some(conn)) => Some(ScmDef(url, conn, s.developerConnection))
          case _                       => None
        }
      )
      val info = PublishInfo(
        organization = p.groupId,
        artifactName = p.artifactId,
        version = p.version,
        description = p.description.map(_.trim.replaceAll("\\s+", " ")),
        homepage = p.url,
        developers = developers,
        licenses = licenses,
        scmInfo = scm
      )
      val repo = p.distributionRepository
        .filterNot(r => r.url.contains("oss.sonatype.org") || r.url.contains("central.sonatype.com"))
        .map(r => MavenPublishRepo(if r.id.nonEmpty then r.id else "maven", r.url))
      MavenPublish(info, repo)
    }
  }

  /** The sbt test interfaces that let Deder run JUnit tests: Maven runs them with Surefire instead. */
  private def testFrameworkInterfaces(p: PomProject, base: os.Path): Seq[String] = {
    val testDeps = p.dependencies.filter(_.scope == "test")
    val jupiter = testDeps.find(d => d.groupId == "org.junit.jupiter" || d.groupId == "org.junit.vintage")
    val junit4 = testDeps.exists(d => d.groupId == "junit" && d.artifactId == "junit")
    val junit4Interface = "com.github.sbt:junit-interface:0.13.3"
    def jupiterInterface(version: Option[String]) = {
      val v = if version.exists(_.startsWith("6.")) then "0.20.0" else "0.16.0"
      s"com.github.sbt.junit:jupiter-interface:$v"
    }
    lazy val imports = testImports(p, base)
    if jupiter.isDefined then {
      val version = jupiter.flatMap(_.version)
      Seq(jupiterInterface(version)) ++ vintageEngine(p, version, imports)
    } else if junit4 then Seq(junit4Interface)
    // JUnit can come from another dependency, e.g. `spring-boot-starter-test`, so look at what the tests use
    else if imports.exists(_.startsWith("org.junit.jupiter.")) then {
      val managed = p.managedDependencies.find(d => d.groupId == "org.junit.jupiter" && d.version.isDefined)
      val version = managed.flatMap(_.version)
      Seq(jupiterInterface(version)) ++ vintageEngine(p, version, imports)
    } else if imports.exists(MavenProjectAnalyzer.JUnit4Imports.contains) then Seq(junit4Interface)
    else Seq.empty
  }

  /** The engine that runs JUnit 3 and 4 tests next to JUnit 5 ones, in the cases when Surefire adds it by itself: always
    * since 3.6, before that only if the Jupiter engine isn't a dependency either.
    */
  private def vintageEngine(p: PomProject, jupiterVersion: Option[String], imports: Set[String]): Option[String] = {
    val jupiterArtifacts = p.dependencies.filter(_.groupId == "org.junit.jupiter").map(_.artifactId).toSet
    val onlyJupiterApi = jupiterArtifacts("junit-jupiter-api") && !jupiterArtifacts("junit-jupiter") && !jupiterArtifacts("junit-jupiter-engine")
    val addedBySurefire = onlyJupiterApi || surefirePlugin(p).flatMap(_.version).exists(isSince(_, 3, 6))
    val declared = p.dependencies.exists(_.groupId == "org.junit.vintage")
    val usesOldJUnit = imports.exists(i => i.startsWith("junit.framework.") || MavenProjectAnalyzer.JUnit4Imports.contains(i))
    jupiterVersion
      .filter(_ => usesOldJUnit && addedBySurefire && !declared)
      .map(v => s"org.junit.vintage:junit-vintage-engine:$v")
  }

  private def isSince(version: String, major: Int, minor: Int): Boolean =
    version.split("[.-]").take(2).map(_.toIntOption) match {
      case Array(Some(a), Some(b)) => a > major || (a == major && b >= minor)
      case _                       => false
    }

  private def testImports(p: PomProject, base: os.Path): Set[String] = {
    val dirs = p.testSourceDirectory.map(os.Path(_)).toSeq ++ Seq(base / "src/test/java", base / "src/test/scala")
    dirs.distinct
      .filter(os.isDir(_))
      .flatMap(os.walk(_))
      .filter(f => os.isFile(f) && Set("java", "scala").contains(f.ext))
      .flatMap(f => MavenProjectAnalyzer.ImportRegex.findAllMatchIn(new String(os.read.bytes(f), "UTF-8")).map(_.group(1)))
      .toSet
  }

  private def uniqueIds(modules: Seq[PomProject]): Seq[String] = {
    val dupArtifactIds = modules.groupBy(_.artifactId).filter(_._2.size > 1).keySet
    modules.map { p =>
      val raw = if dupArtifactIds.contains(p.artifactId) then s"${p.groupId}.${p.artifactId}" else p.artifactId
      raw.replaceAll("[^.a-zA-Z0-9_-]", "-")
    }
  }
}

object MavenProjectAnalyzer {

  /** The test classes that Surefire runs if `includes` isn't set. */
  private val DefaultTestIncludes = Seq("**/Test*.java", "**/*Test.java", "**/*Tests.java", "**/*TestCase.java")

  private val TestAnnotation = """(?m)^\s*@(Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\b""".r

  private val HiddenPackages = """\b(sun\.misc|sun\.reflect|com\.sun\.nio\.file)\.""".r


  private val ImportRegex = """(?m)^\s*import\s+(?:static\s+)?([\w.]+)""".r
  private val JUnit4Imports = Set("org.junit.Test", "org.junit.runner.RunWith")

  private val CentralUrls = Set(
    "https://repo.maven.apache.org/maven2",
    "http://repo.maven.apache.org/maven2",
    "https://repo1.maven.org/maven2",
    "http://repo1.maven.org/maven2"
  )

  // packaging types that resolve to a plain JAR
  private val JarTypes = Set("jar", "test-jar", "bundle", "maven-plugin", "ejb")

  private val MainClassPlugins = Seq(
    "maven-jar-plugin",
    "maven-shade-plugin",
    "maven-assembly-plugin",
    "exec-maven-plugin",
    "spring-boot-maven-plugin"
  )

  // after sources are generated, up to the JAR and the tests
  private val BuildStepPhases = Set(
    "compile", "process-classes", "test-compile", "process-test-classes", "test", "prepare-package", "package"
  )

  // Pkl keywords and names that a local const can't use
  private val PklReserved = Set(
    "abstract", "amends", "as", "class", "const", "else", "extends", "external", "false", "fixed", "for", "function",
    "hidden", "if", "import", "in", "is", "let", "local", "module", "new", "nothing", "null", "open", "out", "outer",
    "override", "protected", "read", "record", "super", "this", "throw", "trace", "true", "typealias", "unknown", "when",
    "modules", "repositories", "plugins", "tools"
  )

  def scalaBinaryVersion(scalaVersion: String): String =
    if scalaVersion.startsWith("3.") then "3" else scalaVersion.split('.').take(2).mkString(".")

  /** `my-lib.core` → `myLibCore`, unique and not a Pkl keyword. */
  def uniqueVarNames(artifactIds: Seq[String]): Seq[String] = {
    val seen = scala.collection.mutable.Set.empty[String]
    artifactIds.map { a =>
      val parts = a.split("[^a-zA-Z0-9]+").filter(_.nonEmpty)
      val camel = parts.headOption.map(_.head.toLower.toString).getOrElse("") +
        parts.headOption.map(_.tail).getOrElse("") +
        parts.drop(1).map(s => s.head.toUpper.toString + s.tail).mkString
      val base0 = if camel.isEmpty then "module" else if camel.head.isDigit then s"m$camel" else camel
      val base = if PklReserved.contains(base0) then s"${base0}Module" else base0
      var name = base
      var i = 2
      while seen.contains(name) do {
        name = s"$base$i"
        i += 1
      }
      seen += name
      name
    }
  }

  /** Splits a command line on whitespace, keeping quoted parts together. */
  def splitArgs(line: String): Seq[String] =
    """"([^"]*)"|'([^']*)'|(\S+)""".r
      .findAllMatchIn(line)
      .map(m => Option(m.group(1)).orElse(Option(m.group(2))).getOrElse(m.group(3)))
      .toSeq

  def coords(d: PomDependency): String =
    s"${d.groupId}:${d.artifactId}${d.version.map(":" + _).getOrElse("")}"

  private def isScalaLibrary(org: String, name: String): Boolean =
    org == "org.scala-lang" && (name == "scala-library" || name.startsWith("scala3-library"))

  /** `org:name`, or `org::name` when the name ends with the module's Scala binary version. */
  private def coordinate(org: String, name: String, scalaBinary: Option[String]): String =
    scalaBinary.map(b => s"_$b").filter(name.endsWith) match {
      case Some(suffix) => s"$org::${name.stripSuffix(suffix)}"
      case None         => s"$org:$name"
    }

  /** Coursier dependency string, e.g. `org::lib:1.0,classifier=x,exclude=org%other`. A Scala artifact suffixed with
    * the module's binary version gets `::`. The version can be left out when a BOM provides it.
    */
  def formatDependency(d: PomDependency, scalaBinary: Option[String], withVersion: Boolean = true): Option[String] =
    d.version.map { version =>
      val base = coordinate(d.groupId, d.artifactId, scalaBinary) + (if withVersion then s":$version" else "")
      val classifier = d.classifier.orElse(Option.when(d.tpe == "test-jar")("tests"))
      val attrs = classifier.map(c => s",classifier=$c").toSeq ++
        Option.when(!JarTypes.contains(d.tpe))(s",type=${d.tpe}") ++
        d.exclusions.map((g, a) => s",exclude=$g%$a")
      base + attrs.mkString
    }
}
