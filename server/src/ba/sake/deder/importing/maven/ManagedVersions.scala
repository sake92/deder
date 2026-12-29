package ba.sake.deder.importing.maven

import java.io.StringReader
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.matching.Regex
import org.apache.maven.model.Model
import org.apache.maven.model.io.xpp3.MavenXpp3Reader

/** A BOM from a repository, with the versions it manages. `coordinate` is `org:name:version`. */
case class MavenBom(coordinate: String, managed: Seq[PomDependency])

/** The library versions a Maven module uses because of its `dependencyManagement`, split into the BOMs that provide
  * them and the rest.
  *
  * @param boms
  *   `bomDeps`, the first one that has a library wins
  * @param versions
  *   all managed libraries, with the version that Maven uses in this module
  * @param forced
  *   the ones among `versions` that the BOMs don't provide
  */
private[maven] case class ManagedVersions(
    boms: Seq[MavenBom],
    versions: Map[(String, String), String],
    forced: Seq[(String, String)]
) {
  // the ones with another scope are kept in `deps`, a BOM may not apply to them
  private val bomVersions = ManagedVersions.bomVersions(boms.map(b => b.copy(managed = b.managed.filter(_.scope == "compile"))))

  /** Whether the BOMs provide exactly the version of this dependency, so that it can be left out. */
  def providedByBom(d: PomDependency): Boolean =
    d.version.isDefined && d.classifier.isEmpty && d.tpe == "jar" &&
      bomVersions.get(ManagedVersions.key(d)) == d.version
}

private[maven] object ManagedVersions {

  /** Maven's key of a managed dependency. */
  private type Key = (String, String, String, Option[String])

  private def key(d: PomDependency): Key = (d.groupId, d.artifactId, d.tpe, d.classifier)

  private def bomVersions(boms: Seq[MavenBom]): Map[Key, String] =
    boms.flatMap(_.managed).distinctBy(key).flatMap(d => d.version.map(key(d) -> _)).toMap

  def of(p: PomProject, boms: Seq[MavenBom]): ManagedVersions = {
    val provided = bomVersions(boms)
    val direct = p.dependencies.filter(_.scope != "system").groupBy(d => (d.groupId, d.artifactId))
    val managed = p.managedDependencies.filter(d => d.scope != "system" && d.version.isDefined)
    val byModule = managed.groupBy(d => (d.groupId, d.artifactId))
    val versions = byModule.map { (module, entries) =>
      // a version declared in the module wins over the managed one
      val declared = direct.getOrElse(module, Seq.empty)
      val main = Seq(declared, entries).flatMap(ds => ds.find(d => d.tpe == "jar" && d.classifier.isEmpty) ++ ds)
      module -> main.flatMap(_.version).head
    }
    val forced = managed.map(d => (d.groupId, d.artifactId)).distinct.filterNot { module =>
      byModule(module).forall(d => provided.get(key(d)).contains(versions(module)))
    }
    ManagedVersions(boms, versions, forced)
  }
}

/** Finds the BOMs of Maven modules. An effective POM has only the versions from them, so this reads the `pom.xml` files:
  * BOMs imported in a module or in its local parents, and the first parent that comes from a repository, which can be
  * used as a BOM too.
  */
private[maven] class BomFinder(projects: Seq[PomProject]) {
  import BomFinder.*

  private val localProjects = projects.map(p => (p.groupId, p.artifactId) -> p).toMap

  /** `org:name:version` of the BOMs, the module's own ones first. */
  def find(p: PomProject): Seq[String] = find(p, Set.empty)

  private def find(p: PomProject, visited: Set[(String, String)]): Seq[String] = {
    val id = (p.groupId, p.artifactId)
    if visited.contains(id) then Seq.empty
    else
      p.baseDir.map(_ / "pom.xml").flatMap(readPom).toSeq.flatMap { pom =>
        collect(pom, propertiesOf(p, pom.model), visited + id)
      }.distinct
  }

  /** The BOMs of the POM and its parents. The properties are those of the module that inherits from it. */
  private def collect(pom: LocalPom, props: Map[String, String], visited: Set[(String, String)]): Seq[String] = {
    val imported = Option(pom.model.getDependencyManagement).toSeq
      .flatMap(_.getDependencies.asScala)
      .filter(_.getScope == "import")
      .flatMap { d =>
        val (org, name) = (interpolate(d.getGroupId, props), interpolate(d.getArtifactId, props))
        localProjects.get((org, name)) match {
          case Some(local) => find(local, visited) // not in a repository, but the BOMs it imports are
          case None        => coordinate(org, name, interpolate(d.getVersion, props))
        }
      }
    val inherited = Option(pom.model.getParent).toSeq.flatMap { parent =>
      val (org, name) = (interpolate(parent.getGroupId, props), interpolate(parent.getArtifactId, props))
      val local = localProjects
        .get((org, name))
        .flatMap(_.baseDir)
        .map(_ / "pom.xml")
        .orElse(parentPath(pom, parent.getRelativePath))
        .filter(_ != pom.path)
        .flatMap(readPom)
        .filter(_.model.getArtifactId == name)
      local match {
        case Some(parentPom) => collect(parentPom, props, visited)
        case None            => coordinate(org, name, interpolate(parent.getVersion, props))
      }
    }
    imported ++ inherited
  }
}

private[maven] object BomFinder {

  private case class LocalPom(path: os.Path, model: Model)

  private val Placeholder = """\$\{([^}]+)\}""".r

  private def readPom(path: os.Path): Option[LocalPom] =
    if !os.isFile(path) then None
    else
      try Some(LocalPom(path, new MavenXpp3Reader().read(new StringReader(os.read(path)), false)))
      catch { case NonFatal(_) => None } // Maven has read it, so at worst its BOMs become forced versions

  private def parentPath(pom: LocalPom, relativePath: String): Option[os.Path] =
    Option(relativePath).map(_.trim).filter(_.nonEmpty).map { r =>
      val path = os.Path(r, pom.path / os.up)
      if os.isDir(path) then path / "pom.xml" else path
    }

  private def coordinate(org: String, name: String, version: String): Option[String] = {
    val parts = Seq(org, name, version)
    Option.when(parts.forall(s => s.nonEmpty && !s.contains("${")))(parts.mkString(":"))
  }

  private def propertiesOf(p: PomProject, model: Model): Map[String, String] = {
    val own = Map("groupId" -> p.groupId, "artifactId" -> p.artifactId, "version" -> p.version)
    val parent = Option(model.getParent).toSeq.flatMap { parent =>
      Seq("groupId" -> parent.getGroupId, "version" -> parent.getVersion).filter(_._2 != null)
    }
    p.properties ++ own.map((k, v) => s"project.$k" -> v) ++ own.map((k, v) => s"pom.$k" -> v) ++
      parent.flatMap((k, v) => Seq(s"project.parent.$k" -> v, s"parent.$k" -> v))
  }

  private def interpolate(value: String, props: Map[String, String]): String = {
    @tailrec
    def loop(s: String, depth: Int): String = {
      val replaced = Placeholder.replaceAllIn(
        s,
        m => Regex.quoteReplacement(props.getOrElse(m.group(1), m.matched))
      )
      if replaced == s || depth == 0 then replaced else loop(replaced, depth - 1)
    }
    loop(Option(value).map(_.trim).getOrElse(""), 10)
  }
}
