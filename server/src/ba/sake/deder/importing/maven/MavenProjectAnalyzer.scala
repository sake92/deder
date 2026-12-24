package ba.sake.deder.importing.maven

import ba.sake.deder.importing.{DeveloperDef, ImportingUtils, LicenseDef, PublishInfo, ScmDef}
import org.codehaus.plexus.util.xml.Xpp3Dom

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
    scalacOptions: Seq[String],
    deps: Seq[String],
    compileOnlyDeps: Seq[String],
    annotationProcessorDeps: Seq[String],
    jars: Seq[String],
    moduleDeps: Seq[String],
    testDeps: Seq[String],
    testAnnotationProcessorDeps: Seq[String],
    testModuleDeps: Seq[String],
    serialTests: Boolean,
    testJvmOptions: Seq[String],
    extraSources: Seq[String],
    extraTestSources: Seq[String],
    extraResources: Seq[String],
    extraTestResources: Seq[String],
    mainClass: Option[String],
    publish: Option[MavenPublish]
)

case class MavenPublish(info: PublishInfo, repository: Option[MavenPublishRepo])
case class MavenPublishRepo(id: String, url: String)

/** Maps Maven projects to Deder modules. Collects warnings for what it can't map. */
class MavenProjectAnalyzer(projectRoot: os.Path) {
  import MavenProjectAnalyzer.*

  private val warningsBuilder = Seq.newBuilder[String]
  private var depsMapped = 0
  private var depsFiltered = 0
  private var depsSkipped = 0

  def warnings: Seq[String] = warningsBuilder.result()
  def dependenciesMapped: Int = depsMapped
  def dependenciesFiltered: Int = depsFiltered
  def dependenciesSkipped: Int = depsSkipped

  private def warn(msg: String): Unit = warningsBuilder += msg

  def analyze(projects: Seq[PomProject]): MavenBuild = {
    val modules = projects.filter { p =>
      if p.packaging == "pom" then false
      else if baseDir(p).forall(!_.startsWith(projectRoot)) then {
        warn(s"Skipping '${p.artifactId}': its directory is outside the project root")
        false
      } else true
    }
    val varNames = uniqueVarNames(modules.map(_.artifactId))
    val ids = uniqueIds(modules)
    val reactor: Map[(String, String), String] =
      modules.zip(varNames).map((p, v) => (p.groupId, p.artifactId) -> v).toMap

    val moduleDefs = modules.zip(varNames).zip(ids).map { case ((p, varName), id) =>
      analyzeModule(p, varName, id, reactor)
    }
    val repositories = projects
      .flatMap(_.repositories)
      .filterNot(r => r.id == "central" || CentralUrls.contains(r.url.stripSuffix("/")))
      .map(_.url)
      .distinct
    MavenBuild(moduleDefs, repositories)
  }

  private def baseDir(p: PomProject): Option[os.Path] =
    p.buildDirectory
      .map(d => os.Path(d) / os.up)
      .orElse(p.sourceDirectory.filter(_.endsWith("src/main/java")).map(d => os.Path(d) / os.up / os.up / os.up))

  private def analyzeModule(
      p: PomProject,
      varName: String,
      id: String,
      reactor: Map[(String, String), String]
  ): MavenModuleDef = {
    val base = baseDir(p).get
    val root = base.relativeTo(projectRoot).toString match {
      case "" => "."
      case r  => r
    }
    val buildDir = p.buildDirectory.map(os.Path(_))
    val scalaVersion = detectScalaVersion(p)
    val scalaBinary = scalaVersion.map(scalaBinaryVersion)
    val isScalaLib = (d: PomDependency) =>
      scalaVersion.isDefined && d.groupId == "org.scala-lang" &&
        (d.artifactId == "scala-library" || d.artifactId.startsWith("scala3-library"))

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
          formatDependency(d, scalaBinary) match {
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
    val testFrameworkDeps = testFrameworkInterfaces(p)
    if p.dependencies.exists(d => d.scope == "test" && d.groupId == "org.testng") then
      warn(s"${p.artifactId}: TestNG tests are not supported by Deder, they won't run")

    val compilerPlugin = p.plugin("maven-compiler-plugin")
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

    val configuredProcessors = compilerPlugin.toSeq.flatMap(annotationProcessors(p, _))
    // javac doesn't look for processors on the classpath when annotationProcessorPaths are set
    val (mainProcessors, testProcessors) =
      if configuredProcessors.nonEmpty then (configuredProcessors, Seq.empty)
      else (classpathProcessors.result(), testClasspathProcessors.result())
    compilerPlugin.foreach(warnSourceFilters(p, _))

    MavenModuleDef(
      varName = varName,
      id = id,
      root = root,
      scalaVersion = scalaVersion,
      javaVersion = detectJavaVersion(p),
      testJavaVersion = detectTestJavaVersion(p).filterNot(detectJavaVersion(p).contains),
      javacOptions = compilerPlugin.toSeq.flatMap(javacOptions),
      scalacOptions = scalaPlugin.toSeq.flatMap(pl => pl.configTexts("args", "arg") ++ pl.configTexts("addScalacArgs")),
      deps = deps.result().distinct,
      compileOnlyDeps = compileOnlyDeps.result().distinct,
      annotationProcessorDeps = mainProcessors.distinct,
      jars = jars.result().distinct,
      moduleDeps = moduleDeps.result().distinct,
      testDeps = (testDepsSeq ++ testFrameworkDeps).distinct,
      testAnnotationProcessorDeps = testProcessors.distinct,
      testModuleDeps = testModuleDeps.result().distinct,
      // Surefire runs test classes one after another unless `parallel` is set; many Maven test suites rely on that
      serialTests = p.dependencies.exists(_.scope == "test") && p.plugin("maven-surefire-plugin").flatMap(_.configText("parallel")).isEmpty,
      testJvmOptions = surefireArgLine(p),
      extraSources = extraSources,
      extraTestSources = extraTestSources,
      extraResources = extraDirs(p.resources, base, buildDir, Set(base / "src/main/resources")),
      extraTestResources = extraDirs(p.testResources, base, buildDir, Set(base / "src/test/resources")),
      mainClass = detectMainClass(p),
      publish = detectPublish(p)
    )
  }

  /** Directories that the Maven layout doesn't cover, relative to the module root. Generated ones (under `target/`)
    * and ones outside the module are left out.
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
      .filter(d => d.startsWith(base) && d != base) // the module root itself: usually for a few files (LICENSE..)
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
    val configs = p.plugin("maven-compiler-plugin").toSeq.flatMap { pl =>
      pl.configuration.toSeq ++ pl.executions.filterNot(_.goals.contains("testCompile")).flatMap(_.configuration)
    }
    findJavaVersion(configs, Seq("release", "target", "source"), p)
  }

  private def detectTestJavaVersion(p: PomProject): Option[String] = {
    val compiler = p.plugin("maven-compiler-plugin").toSeq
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
    (args ++ single ++ parameters).distinct
  }

  /** Deder compiles all sources in the source directories. */
  private def warnSourceFilters(p: PomProject, compiler: PomPlugin): Unit =
    Seq("includes" -> "include", "excludes" -> "exclude", "testIncludes" -> "testInclude", "testExcludes" -> "testExclude")
      .foreach { (listName, elementName) =>
        val patterns = compiler
          .configElements(listName, elementName)
          .flatMap(PomDom.text)
          .distinct
          .filterNot(p => p.endsWith("package-info.java") || p.endsWith("module-info.java"))
        if patterns.nonEmpty then
          warn(
            s"${p.artifactId}: ignored $listName of maven-compiler-plugin (${patterns.mkString(", ")}): " +
              "Deder compiles all files in the source directories"
          )
      }

  private def annotationProcessors(p: PomProject, compiler: PomPlugin): Seq[String] =
    compiler.configElements("annotationProcessorPaths", "path").flatMap { path =>
      val g = PomDom.childText(path, "groupId").getOrElse("")
      val a = PomDom.childText(path, "artifactId").getOrElse("")
      val v = PomDom
        .childText(path, "version")
        .orElse(p.managedDependencies.find(d => d.groupId == g && d.artifactId == a).flatMap(_.version))
      v match {
        case Some(version) => Some(s"$g:$a:$version")
        case None =>
          warn(s"${p.artifactId}: skipped annotation processor $g:$a: no version")
          None
      }
    }

  /** Surefire's `argLine`, from its configuration or the `argLine` property it reads by default. Placeholders left
    * for other plugins to fill in (e.g. JaCoCo's `@{argLine}`) are dropped.
    */
  private def surefireArgLine(p: PomProject): Seq[String] =
    p.plugin("maven-surefire-plugin")
      .flatMap(_.configText("argLine"))
      .orElse(p.properties.get("argLine"))
      .toSeq
      .flatMap(splitArgs)
      .filterNot(a => a.contains("${") || a.contains("@{"))

  private def detectMainClass(p: PomProject): Option[String] =
    MainClassPlugins.iterator
      .flatMap(p.plugin)
      .flatMap(_.deepConfigText("mainClass"))
      .find(!_.contains("${"))
      .orElse(p.properties.get("exec.mainClass"))

  private def detectPublish(p: PomProject): Option[MavenPublish] = {
    val deploySkipped = p.properties.get("maven.deploy.skip").contains("true") ||
      p.plugin("maven-deploy-plugin").flatMap(_.configText("skip")).contains("true")
    Option.when(!deploySkipped && (p.licenses.nonEmpty || p.distributionRepository.isDefined)) {
      val developers = p.developers.flatMap { d =>
        (d.id.orElse(d.name), d.name.orElse(d.id), d.email) match {
          case (Some(id), Some(name), Some(email)) => Some(DeveloperDef(id, name, email))
          case _ =>
            warn(s"${p.artifactId}: skipped developer ${d.name.orElse(d.id).getOrElse("?")}: Deder needs id, name and email")
            None
        }
      }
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
  private def testFrameworkInterfaces(p: PomProject): Seq[String] = {
    val testDeps = p.dependencies.filter(_.scope == "test")
    val jupiter = testDeps.find(d => d.groupId == "org.junit.jupiter" || d.groupId == "org.junit.vintage")
    val junit4 = testDeps.exists(d => d.groupId == "junit" && d.artifactId == "junit")
    jupiter.map { d =>
      val v = if d.version.exists(_.startsWith("6.")) then "0.20.0" else "0.16.0"
      s"com.github.sbt.junit:jupiter-interface:$v"
    }.toSeq ++ Option.when(junit4 && jupiter.isEmpty)("com.github.sbt:junit-interface:0.13.3")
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

  /** Coursier dependency string, e.g. `org::lib:1.0,classifier=x,exclude=org%other`. A Scala artifact suffixed with
    * the module's binary version gets `::`.
    */
  def formatDependency(d: PomDependency, scalaBinary: Option[String]): Option[String] =
    d.version.map { version =>
      val crossSuffix = scalaBinary.map(b => s"_$b").filter(d.artifactId.endsWith)
      val base = crossSuffix match {
        case Some(suffix) => s"${d.groupId}::${d.artifactId.stripSuffix(suffix)}:$version"
        case None         => s"${d.groupId}:${d.artifactId}:$version"
      }
      val classifier = d.classifier.orElse(Option.when(d.tpe == "test-jar")("tests"))
      val attrs = classifier.map(c => s",classifier=$c").toSeq ++
        Option.when(!JarTypes.contains(d.tpe))(s",type=${d.tpe}") ++
        d.exclusions.map((g, a) => s",exclude=$g%$a")
      base + attrs.mkString
    }
}
