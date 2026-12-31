package ba.sake.deder.importing.maven

/** Sources that Maven plugins generate, e.g. from templates, grammars or `.proto` files. Deder can't run these plugins,
  * so the sources are copied next to the other ones of the module.
  */
object MavenGeneratedSources {

  /** Directories to add to a module, relative to its root. */
  case class Dirs(main: Seq[String], test: Seq[String])

  /** Generates everything that Maven needs to compile main and test sources, but doesn't compile them. */
  val MavenArgs: Seq[String] =
    Seq("-B", "-q", "-fae", "process-test-resources", "-Dmaven.main.skip=true") ++
      Seq("checkstyle", "enforcer", "rat", "spotbugs", "pmd", "license").map(check => s"-D$check.skip=true") ++
      Seq("-Dspotless.check.skip=true")

  private val packageRegex = """(?m)^\s*package\s+([\w.]+)""".r

  // common plugins that don't generate sources, builds that have only these are imported faster
  private val otherPlugins = Set(
    "animal-sniffer-maven-plugin", "build-helper-maven-plugin", "bnd-maven-plugin", "central-publishing-maven-plugin",
    "coveralls-maven-plugin", "cyclonedx-maven-plugin", "flatten-maven-plugin", "git-commit-id-maven-plugin",
    "jacoco-maven-plugin", "japicmp-maven-plugin", "license-maven-plugin", "maven-assembly-plugin", "maven-bundle-plugin",
    "maven-checkstyle-plugin", "maven-clean-plugin", "maven-compiler-plugin", "maven-dependency-plugin",
    "maven-deploy-plugin", "maven-enforcer-plugin", "maven-failsafe-plugin", "maven-gpg-plugin", "maven-install-plugin",
    "maven-jar-plugin", "maven-javadoc-plugin", "maven-pmd-plugin", "maven-release-plugin", "maven-resources-plugin",
    "maven-shade-plugin", "maven-site-plugin", "maven-source-plugin", "maven-surefire-plugin", "maven-toolchains-plugin",
    "maven-war-plugin", "native-maven-plugin", "nexus-staging-maven-plugin", "scala-maven-plugin", "sonar-maven-plugin",
    "spotbugs-maven-plugin", "spotless-maven-plugin", "spring-boot-maven-plugin", "versions-maven-plugin"
  )

  /** Whether the build has plugins that could generate sources. */
  def isNeeded(projects: Seq[PomProject]): Boolean =
    projects.flatMap(_.plugins).exists { p =>
      !otherPlugins.contains(p.artifactId) && p.executions.exists(!_.phase.contains("none"))
    }

  /** Copies the sources from `target` to `src_generated`.
    * @return
    *   how many files were copied, and the directories to add, by the directory of the module
    */
  def copy(projects: Seq[PomProject], projectRoot: os.Path): (Int, Map[os.Path, Dirs]) = {
    val copied = for {
      p <- projects
      base <- p.baseDir.toSeq if base.startsWith(projectRoot)
      buildDir = p.buildDirectory.fold(base / "target")(os.Path(_))
    } yield {
      val Seq(main, test) = Seq("main" -> "generated-sources", "test" -> "generated-test-sources").map { (scope, dir) =>
        val files = sourcesIn(buildDir / dir)
        files.foreach((relPath, file) => os.copy.over(file, base / "src_generated" / scope / relPath, createFolders = true))
        (files.size, Option.when(files.nonEmpty)(s"src_generated/$scope").toSeq)
      }
      (main._1 + test._1, base -> Dirs(main._2, test._2))
    }
    (copied.map(_._1).sum, copied.map(_._2).toMap)
  }

  /** Sources by their path in a source directory. Each plugin has its own layout, so that's found from the package. */
  private def sourcesIn(dir: os.Path): Map[os.SubPath, os.Path] =
    if !os.isDir(dir) then Map.empty
    else
      os.list(dir)
        // the compiler makes these again
        .filterNot(d => Set("annotations", "test-annotations").contains(d.last))
        .flatMap(d => if os.isDir(d) then os.walk(d) else Seq(d))
        .filter(f => Set("java", "scala").contains(f.ext) && os.isFile(f))
        .map { file =>
          val pkg = packageRegex.findFirstMatchIn(os.read(file)).fold(os.sub)(m => os.SubPath(m.group(1).replace('.', '/')))
          (pkg / file.last) -> file
        }
        .toMap
}
