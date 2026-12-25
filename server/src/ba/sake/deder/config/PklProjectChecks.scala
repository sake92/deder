package ba.sake.deder.config

import scala.util.Try
import ba.sake.tupson.{*, given}

/** Checks of the resolved Pkl dependencies (`PklProject.deps.json`) that Pkl itself reports badly or not at all. */
object PklProjectChecks {

  /** The Deder config package: `package://pkg.pkl-lang.org/github.com/sake92/deder/config@<version>`. */
  val ConfigPackagePath = "pkg.pkl-lang.org/github.com/sake92/deder/config"

  private case class ResolvedDependency(uri: String, path: Option[String] = None) derives JsonRW
  private case class DepsFile(resolvedDependencies: Map[String, ResolvedDependency]) derives JsonRW
  private case class PackageMetadata(dependencies: Map[String, PackageMetadataDependency] = Map.empty) derives JsonRW
  private case class PackageMetadataDependency(uri: String) derives JsonRW

  /** A resolved package: `uri` without scheme and version, e.g. `pkg.pkl-lang.org/github.com/sake92/deder/config`. */
  case class Resolved(path: String, version: String, local: Boolean)

  def resolved(depsFile: os.Path): Seq[Resolved] =
    Try(os.read(depsFile).parseJson[DepsFile]).toOption.toSeq.flatMap(_.resolvedDependencies.toSeq).map {
      case (key, dep) =>
        val (path, version) = splitVersion(dep.uri)
        Resolved(path, version, local = dep.path.isDefined)
    }

  /** Problems with the resolved dependencies of the Pkl project in `projectDir`, as messages for the user. Empty when
    * it is not a Pkl project or everything is fine.
    */
  def check(projectDir: os.Path, serverVersion: Option[String]): Seq[String] = {
    val depsFile = projectDir / PklEvaluators.DepsFileName
    if !os.exists(depsFile) then Seq.empty
    else {
      val all = resolved(depsFile)
      val configs = all.filter(_.path == ConfigPackagePath)
      if configs.size > 1 then Seq(mixedMajorsMessage(projectDir, configs, all))
      else
        configs.headOption.toSeq.flatMap { config =>
          serverVersion.filter(isRelease).filter(_.stripPrefix("v") != config.version).filterNot(_ => config.local).map { server =>
            s"""This Deder server is version ${server.stripPrefix("v")}, but the project's Pkl dependencies resolved Deder config ${config.version} (see PklProject.deps.json).
               |Restart the server with `deder shutdown`, so that Deder ${config.version} starts.
               |${pluginNeedsNewer(server, config.version)}""".stripMargin.trim
          }
        }
    }
  }

  private def mixedMajorsMessage(projectDir: os.Path, configs: Seq[Resolved], all: Seq[Resolved]): String = {
    val versions = configs.map(_.version).sorted
    // the Deder major version PklProject asks for, as recorded at resolution
    val declaredFile = projectDir / ".deder" / "pkl-declared-deps.txt"
    val declaredMajor = Try(os.read.lines(declaredFile)).toOption.toSeq.flatten
      .collectFirst { case line if line.contains(s"$ConfigPackagePath@") => major(splitVersion(line)._2) }
    val suspects = declaredMajor.toSeq.flatMap { wanted =>
      all.filterNot(_.path == ConfigPackagePath).filterNot { pkg =>
        // known to be built for the wanted major: its metadata (cached once downloaded) says so
        packageDependencies(pkg).exists(uri =>
          uri.startsWith(s"package://$ConfigPackagePath@") && major(splitVersion(uri)._2) == wanted
        )
      }.map(pkg => s"  ${pkg.path}@${pkg.version}").map(line => (wanted, line))
    }
    val suspectsText = suspects.headOption match {
      case Some((wanted, _)) =>
        s"Packages not built for Deder $wanted.x (PklProject's `deder/config`):\n${suspects.map(_._2).mkString("\n")}"
      case None => ""
    }
    s"""The project's Pkl dependencies need several major versions of Deder config: ${versions.mkString(", ")}.
       |A plugin was built for another major version of Deder.
       |$suspectsText
       |Use plugin versions built for the same Deder major version as PklProject's `deder/config`.""".stripMargin
      .linesIterator.filter(_.nonEmpty).mkString("\n")
  }

  // <cacheDir>/package-2/<host>/<path>@<version>/<name>@<version>.json
  private def packageDependencies(pkg: Resolved): Seq[String] = {
    val name = pkg.path.split('/').last
    val metadata = PklEvaluators.cacheDir / "package-2" / os.RelPath(s"${pkg.path}@${pkg.version}") /
      s"$name@${pkg.version}.json"
    Try(os.read(metadata).parseJson[PackageMetadata]).toOption.toSeq.flatMap(_.dependencies.values.map(_.uri))
  }

  private def pluginNeedsNewer(server: String, resolved: String): String = {
    val newer = org.pkl.core.Version.parseOrNull(resolved)
    val current = org.pkl.core.Version.parseOrNull(server.stripPrefix("v"))
    if newer != null && current != null && newer.compareTo(current) > 0 then
      s"If you didn't change the Deder version, a plugin needs a newer Deder: set `deder/config@$resolved` in PklProject."
    else ""
  }

  private def splitVersion(uri: String): (String, String) = {
    val noScheme = uri.replaceFirst("^[a-z]+://", "")
    val at = noScheme.lastIndexOf('@')
    if at < 0 then (noScheme, "") else (noScheme.take(at), noScheme.drop(at + 1))
  }

  private def major(version: String): String = version.takeWhile(_ != '.')

  // releases and release candidates (1.0.0-rc.1); early-access, snapshots and local builds skip the version check
  private def isRelease(version: String): Boolean =
    version.stripPrefix("v").matches("""\d+\.\d+\.\d+(-rc\.\d+)?""")
}
