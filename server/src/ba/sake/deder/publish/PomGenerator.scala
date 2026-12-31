package ba.sake.deder.publish

import java.io.StringWriter
import scala.jdk.CollectionConverters.*
import org.apache.maven.model.{Model, Scm}
import org.apache.maven.model.io.xpp3.MavenXpp3Writer
import ba.sake.deder.deps.Dependency
import ba.sake.deder.config.DederProject.PomSettings as PklPomSettings

object PomGenerator {

  def generate(
      groupId: String,
      artifactId: String,
      version: String,
      dependencies: Seq[Dependency],
      pomSettings: PklPomSettings,
      moduleDepsPomSettings: Seq[PomSettings],
      boms: Seq[String] = Seq.empty,
      forcedVersions: Seq[String] = Seq.empty,
      packaging: String = "jar",
      managedModules: Seq[PomSettings] = Seq.empty,
      providedDependencies: Seq[Dependency] = Seq.empty
  ): String = {
    val model = new Model()
    model.setModelVersion("4.0.0")
    model.setName(pomSettings.name)
    model.setGroupId(groupId)
    model.setArtifactId(artifactId)
    model.setVersion(version)
    model.setPackaging(packaging) // not written if it's "jar", the default
    model.setDescription(pomSettings.description)
    model.setUrl(pomSettings.url)
    model.setLicenses(pomSettings.licenses.asScala.map { l =>
      val license = new org.apache.maven.model.License()
      license.setName(l.name)
      license.setUrl(l.url)
      license
    }.asJava)
    model.setDevelopers(pomSettings.developers.asScala.map { d =>
      val dev = new org.apache.maven.model.Developer()
      dev.setId(d.id)
      dev.setName(d.name)
      dev.setEmail(d.email)
      dev
    }.asJava)
    if (pomSettings.scm != null) {
      val scm = new Scm()
      scm.setUrl(pomSettings.scm.url)
      scm.setConnection(pomSettings.scm.connection)
      scm.setDeveloperConnection(pomSettings.scm.developerConnection)
      model.setScm(scm)
    }

    // sbt and Coursier read it from there
    Option(pomSettings.versionScheme).foreach(scheme => model.addProperty("info.versionScheme", scheme.toString))

    val mavenDependencies = new java.util.ArrayList[org.apache.maven.model.Dependency]()
    def addDependency(dep: Dependency, defaultScope: Option[String]): Unit = {
      val coursierDep = dep.applied
      val d = new org.apache.maven.model.Dependency()
      d.setGroupId(coursierDep.module.organization)
      d.setArtifactId(coursierDep.module.name)
      d.setVersion(coursierDep.version)
      dep.classifier.foreach(d.setClassifier)
      // Maven has no separate extension, an unknown type is used as the extension
      dep.artifactType.orElse(dep.artifactExtension).foreach(d.setType)
      d.setScope(coursierDep.userParamsMap.getOrElse("scope", Seq.empty).headOption.flatten.orElse(defaultScope).orNull)
      coursierDep.exclude.toSeq.map(m => (m.organization, m.name)).sorted.foreach { (organization, name) =>
        val exclusion = new org.apache.maven.model.Exclusion()
        exclusion.setGroupId(organization)
        exclusion.setArtifactId(name)
        d.addExclusion(exclusion)
      }
      // Maven allows a library only once, e.g. not both at runtime and as provided
      if !mavenDependencies.asScala.exists(_.getManagementKey == d.getManagementKey) || defaultScope.isEmpty then
        mavenDependencies.add(d)
    }
    dependencies.foreach(addDependency(_, defaultScope = None))
    providedDependencies.foreach(addDependency(_, defaultScope = Some("provided")))
    moduleDepsPomSettings.foreach { moduleDep =>
      val d = new org.apache.maven.model.Dependency()
      d.setGroupId(moduleDep.groupId)
      d.setArtifactId(moduleDep.artifactId)
      d.setVersion(moduleDep.version)
      mavenDependencies.add(d)
    }
    model.setDependencies(mavenDependencies)

    // so that consumers get the same versions of transitive dependencies
    if boms.nonEmpty || forcedVersions.nonEmpty || managedModules.nonEmpty then {
      val management = new org.apache.maven.model.DependencyManagement()
      def manage(coordinate: String): org.apache.maven.model.Dependency = {
        val Array(managedGroupId, managedArtifactId, managedVersion) = coordinate.split(":", 3): @unchecked
        val d = new org.apache.maven.model.Dependency()
        d.setGroupId(managedGroupId)
        d.setArtifactId(managedArtifactId)
        d.setVersion(managedVersion)
        management.addDependency(d)
        d
      }
      managedModules.foreach(m => manage(s"${m.groupId}:${m.artifactId}:${m.version}"))
      forcedVersions.foreach(manage)
      boms.foreach { bom =>
        val d = manage(bom)
        d.setType("pom")
        d.setScope("import")
      }
      model.setDependencyManagement(management)
    }

    val writer = new MavenXpp3Writer()
    val stringWriter = new StringWriter()
    writer.write(stringWriter, model)
    stringWriter.toString
  }
}
