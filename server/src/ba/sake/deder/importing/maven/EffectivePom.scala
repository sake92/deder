package ba.sake.deder.importing.maven

import java.io.StringReader
import scala.jdk.CollectionConverters.*
import org.apache.maven.model.{Dependency, Model, Plugin}
import org.apache.maven.model.io.xpp3.MavenXpp3Reader
import org.codehaus.plexus.util.xml.Xpp3Dom

/** The parts of a Maven effective POM (`mvn help:effective-pom`) that the importer reads. In an effective POM the
  * parent POMs, profiles, dependency management and properties are already applied, and paths are absolute.
  */
case class PomProject(
    groupId: String,
    artifactId: String,
    version: String,
    packaging: String,
    description: Option[String],
    url: Option[String],
    licenses: Seq[PomLicense],
    developers: Seq[PomDeveloper],
    scm: Option[PomScm],
    properties: Map[String, String],
    dependencies: Seq[PomDependency],
    managedDependencies: Seq[PomDependency],
    repositories: Seq[PomRepository],
    distributionRepository: Option[PomRepository],
    buildDirectory: Option[String],
    sourceDirectory: Option[String],
    testSourceDirectory: Option[String],
    resources: Seq[String],
    testResources: Seq[String],
    filteredResources: Seq[String], // the directories, of main and test resources
    plugins: Seq[PomPlugin]
):
  def plugin(artifactId: String): Option[PomPlugin] = plugins.find(_.artifactId == artifactId)

  def baseDir: Option[os.Path] =
    buildDirectory
      .map(d => os.Path(d) / os.up)
      .orElse(sourceDirectory.filter(_.endsWith("src/main/java")).map(d => os.Path(d) / os.up / os.up / os.up))

case class PomDependency(
    groupId: String,
    artifactId: String,
    version: Option[String],
    scope: String,
    tpe: String,
    classifier: Option[String],
    systemPath: Option[String],
    exclusions: Seq[(String, String)]
)

case class PomLicense(name: Option[String], url: Option[String])
case class PomDeveloper(id: Option[String], name: Option[String], email: Option[String])
case class PomScm(url: Option[String], connection: Option[String], developerConnection: Option[String])
case class PomRepository(id: String, url: String)

case class PomExecution(id: String, phase: Option[String], goals: Seq[String], configuration: Option[Xpp3Dom]):

  /** Whether it compiles classes for a newer Java version, into `META-INF/versions`. */
  def isMultiRelease: Boolean =
    configuration.exists(c => PomDom.childText(c, "multiReleaseOutput").contains("true"))

case class PomPlugin(
    groupId: String,
    artifactId: String,
    version: Option[String],
    configuration: Option[Xpp3Dom],
    executions: Seq[PomExecution]
):

  /** The plugin-level configuration first, then those of its executions. */
  def configurations: Seq[Xpp3Dom] = configuration.toSeq ++ executions.flatMap(_.configuration)

  /** Executions of `goal` that run in addition to the one Maven always has, `default-<goal>`. When that one is disabled,
    * the others replace it, except those for a multi-release JAR.
    */
  def additionalExecutions(goal: String): Seq[PomExecution] = {
    val (default, others) = executions.filter(_.goals.contains(goal)).partition(_.id == s"default-$goal")
    if default.exists(!_.phase.contains("none")) then others else others.filter(_.isMultiRelease)
  }

  def withoutAdditionalExecutions(goals: String*): PomPlugin = {
    val additional = goals.flatMap(additionalExecutions)
    copy(executions = executions.filterNot(additional.contains))
  }

  /** Elements at `path` in the configurations used by `goal`. */
  def goalConfigElements(goal: String, path: String*): Seq[Xpp3Dom] = {
    val goalExecutions = executions.filter(_.goals.contains(goal))
    if goalExecutions.isEmpty then Seq.empty
    else (configuration.toSeq ++ goalExecutions.flatMap(_.configuration)).flatMap(c => PomDom.pathAll(c, path))
  }

  /** Only with the configuration that `goal` uses. In the effective POM, the one of an execution has the plugin's too. */
  def forGoal(goal: String): PomPlugin = {
    val goalExecutions = executions.filter(e => e.goals.contains(goal) && e.configuration.nonEmpty)
    copy(configuration = if goalExecutions.isEmpty then configuration else None, executions = goalExecutions)
  }

  /** Text of the first element at `path` in any of the configurations. */
  def configText(path: String*): Option[String] =
    configurations.iterator.flatMap(c => PomDom.path(c, path).flatMap(PomDom.text)).nextOption()

  /** Texts of all elements at `path`, from the first configuration that has any. */
  def configTexts(path: String*): Seq[String] =
    configurations.iterator
      .map(c => PomDom.pathAll(c, path).flatMap(PomDom.text))
      .find(_.nonEmpty)
      .getOrElse(Seq.empty)

  /** Elements at `path` in all configurations. */
  def configElements(path: String*): Seq[Xpp3Dom] =
    configurations.flatMap(c => PomDom.pathAll(c, path))

  /** Text of the first element named `name` anywhere in the configurations. */
  def deepConfigText(name: String): Option[String] =
    configurations.iterator.flatMap(c => PomDom.descendants(c, name).flatMap(PomDom.text)).nextOption()

object EffectivePom {

  // `<projects>` has no Maven model, so each `<project>` is read on its own
  private val ProjectRegex = """(?s)<project[\s>].*?</project>""".r

  /** Parses the output of `mvn help:effective-pom`: one `<project>`, or several wrapped in `<projects>`. */
  def parse(xml: String): Seq[PomProject] = {
    val projectXmls = ProjectRegex.findAllIn(xml).toSeq
    if projectXmls.isEmpty then throw IllegalArgumentException("No <project> found in the effective POM")
    projectXmls.map(p => fromModel(new MavenXpp3Reader().read(new StringReader(p), false)))
  }

  private def fromModel(m: Model): PomProject = {
    val parent = Option(m.getParent)
    val build = Option(m.getBuild)
    PomProject(
      groupId = opt(m.getGroupId).orElse(parent.flatMap(p => opt(p.getGroupId))).getOrElse(""),
      artifactId = opt(m.getArtifactId).getOrElse(throw IllegalArgumentException("Project without artifactId")),
      version = opt(m.getVersion).orElse(parent.flatMap(p => opt(p.getVersion))).getOrElse(""),
      packaging = opt(m.getPackaging).getOrElse("jar"),
      description = opt(m.getDescription),
      url = opt(m.getUrl),
      licenses = m.getLicenses.asScala.toSeq.map(l => PomLicense(opt(l.getName), opt(l.getUrl))),
      developers = m.getDevelopers.asScala.toSeq.map(d => PomDeveloper(opt(d.getId), opt(d.getName), opt(d.getEmail))),
      scm = Option(m.getScm).map(s => PomScm(opt(s.getUrl), opt(s.getConnection), opt(s.getDeveloperConnection))),
      properties = m.getProperties.asScala.toMap,
      dependencies = m.getDependencies.asScala.toSeq.map(fromDependency),
      managedDependencies =
        Option(m.getDependencyManagement).toSeq.flatMap(_.getDependencies.asScala).map(fromDependency),
      repositories = m.getRepositories.asScala.toSeq.flatMap(r => opt(r.getUrl).map(PomRepository(opt(r.getId).getOrElse(""), _))),
      distributionRepository = Option(m.getDistributionManagement)
        .flatMap(dm => Option(dm.getRepository))
        .flatMap(r => opt(r.getUrl).map(PomRepository(opt(r.getId).getOrElse(""), _))),
      buildDirectory = build.flatMap(b => opt(b.getDirectory)),
      sourceDirectory = build.flatMap(b => opt(b.getSourceDirectory)),
      testSourceDirectory = build.flatMap(b => opt(b.getTestSourceDirectory)),
      resources = build.toSeq.flatMap(_.getResources.asScala).flatMap(r => opt(r.getDirectory)),
      testResources = build.toSeq.flatMap(_.getTestResources.asScala).flatMap(r => opt(r.getDirectory)),
      filteredResources = build.toSeq
        .flatMap(b => b.getResources.asScala ++ b.getTestResources.asScala)
        .filter(_.isFiltering)
        .flatMap(r => opt(r.getDirectory))
        .distinct,
      plugins = build.toSeq.flatMap(_.getPlugins.asScala).map(fromPlugin)
    )
  }

  private def fromDependency(d: Dependency): PomDependency =
    PomDependency(
      groupId = opt(d.getGroupId).getOrElse(""),
      artifactId = opt(d.getArtifactId).getOrElse(""),
      version = opt(d.getVersion),
      scope = opt(d.getScope).getOrElse("compile"),
      tpe = opt(d.getType).getOrElse("jar"),
      classifier = opt(d.getClassifier),
      systemPath = opt(d.getSystemPath),
      exclusions = d.getExclusions.asScala.toSeq.map(e =>
        opt(e.getGroupId).getOrElse("*") -> opt(e.getArtifactId).getOrElse("*")
      )
    )

  private def fromPlugin(p: Plugin): PomPlugin = {
    def dom(configuration: Object): Option[Xpp3Dom] = Option(configuration).collect { case d: Xpp3Dom => d }
    PomPlugin(
      groupId = opt(p.getGroupId).getOrElse("org.apache.maven.plugins"),
      artifactId = opt(p.getArtifactId).getOrElse(""),
      version = opt(p.getVersion),
      configuration = dom(p.getConfiguration),
      executions = p.getExecutions.asScala.toSeq.map(e =>
        PomExecution(e.getId, opt(e.getPhase), e.getGoals.asScala.toSeq, dom(e.getConfiguration))
      )
    )
  }

  private def opt(s: String): Option[String] = Option(s).map(_.trim).filter(_.nonEmpty)
}

/** Navigating plugin configuration. */
private[maven] object PomDom {

  def text(e: Xpp3Dom): Option[String] = Option(e.getValue).map(_.trim).filter(_.nonEmpty)

  def childText(e: Xpp3Dom, name: String): Option[String] = Option(e.getChild(name)).flatMap(text)

  def path(e: Xpp3Dom, names: Seq[String]): Option[Xpp3Dom] = pathAll(e, names).headOption

  def pathAll(e: Xpp3Dom, names: Seq[String]): Seq[Xpp3Dom] =
    names.foldLeft(Seq(e))((elems, name) => elems.flatMap(_.getChildren(name).toSeq))

  def descendants(e: Xpp3Dom, name: String): Seq[Xpp3Dom] =
    e.getChildren.toSeq.flatMap(c => (if c.getName == name then Seq(c) else Seq.empty) ++ descendants(c, name))
}
