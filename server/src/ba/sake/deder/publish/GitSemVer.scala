package ba.sake.deder.publish

import scala.util.Try
import com.typesafe.scalalogging.StrictLogging

/** Derives a semver version from the nearest git tag.
  *
  * Inspired by https://github.com/mdomke/git-semver
  *
  * Algorithm:
  *   1. Run `git describe --tags --dirty --match "v[0-9]*.*.*" --match "[0-9]*.*.*"` from the project root
  *   2. If exactly on a tag `vX.Y.Z` with clean working tree, return `X.Y.Z`
  *   3. If dirty or commits ahead, return `X.Y.(Z+1)-SNAPSHOT`
  *   4. If no matching tag or git not available, return `0.1.0-SNAPSHOT`
  *
  * Snapshot mode (`DEDER_VERSION_SNAPSHOT=true`) never resolves a release version, so a CI workflow can't publish a
  * release just because a tag was pushed while it was running:
  *   - exactly on a clean tag `vX.Y.Z` returns `X.Y.(Z+1)-SNAPSHOT`
  *   - on (or after) a pre-release tag `vX.Y.Z-RC1` returns `X.Y.Z-SNAPSHOT`
  */
object GitSemVer extends StrictLogging {

  val DefaultVersion = "0.1.0-SNAPSHOT"

  /** Env var that forces snapshot versions. Read from the CLI client's env, see [[snapshotRequested]]. */
  val SnapshotEnvVar = "DEDER_VERSION_SNAPSHOT"

  // git describe output when commits ahead: v1.2.3-5-gabcdef or v1.2.3-5-gabcdef-dirty
  private val DescribeAheadRegex = """^v?(\d+)\.(\d+)\.(\d+)-(\d+)-g[0-9a-f]+(-dirty)?$""".r

  // exact tag but dirty: v1.2.3-dirty
  private val ExactDirtyRegex = """^v?(\d+)\.(\d+)\.(\d+)-dirty$""".r

  // commits after a pre-release tag, or a dirty tree on one: v1.2.3-rc.1-5-gabcdef, v1.2.3-rc.1-dirty
  private val PreReleaseAheadRegex = """^v?(\d+)\.(\d+)\.(\d+)-[0-9A-Za-z.-]+?(-\d+-g[0-9a-f]+(-dirty)?|-dirty)$""".r

  // matches: v1.2.3 or 1.2.3 (with optional v prefix)
  private val SemverTagRegex = """^v?(\d+)\.(\d+)\.(\d+)(.*)$""".r

  /** Detect the version from git tags in the given directory.
    *
    * @param cwd
    *   the directory to run git in (typically the project root)
    * @return
    *   the resolved semver version string
    */
  def detectVersion(cwd: os.Path, snapshot: Boolean = false): String =
    gitDescribe(cwd) match {
      case Some(described) => parseDescribeOutput(described, snapshot)
      case None            => DefaultVersion
    }

  /** Whether snapshot mode is requested via [[SnapshotEnvVar]].
    *
    * CLI requests carry the client's env, so it is read per request and does not need a server restart. Requests
    * without a client env (e.g. BSP) fall back to the server's own env.
    */
  def snapshotRequested(clientEnv: Map[String, String], serverEnv: Map[String, String]): Boolean =
    val env = if clientEnv.nonEmpty then clientEnv else serverEnv
    env.get(SnapshotEnvVar).exists(_.trim.equalsIgnoreCase("true"))

  private[publish] def gitDescribe(cwd: os.Path): Option[String] =
    Try {
      val result = os.proc("git", "describe", "--tags", "--dirty", "--match", "v[0-9]*.*.*", "--match", "[0-9]*.*.*")
        .call(cwd = cwd, stderr = os.Pipe, check = false)
      Option.when(result.exitCode == 0)(result.out.text().trim)
    }.recover { case e: Exception =>
      logger.debug(s"Git not available or failed: ${e.getMessage}")
      None
    }.getOrElse(None)

  private[publish] def parseDescribeOutput(described: String, snapshot: Boolean = false): String =
    described match {
      case DescribeAheadRegex(major, minor, patch, _, _) =>
        // N commits ahead of tag (clean or dirty) => bump patch, SNAPSHOT
        s"$major.$minor.${patch.toInt + 1}-SNAPSHOT"
      case ExactDirtyRegex(major, minor, patch) =>
        // exactly on tag but dirty working tree => bump patch, SNAPSHOT
        s"$major.$minor.${patch.toInt + 1}-SNAPSHOT"
      case PreReleaseAheadRegex(major, minor, patch, _, _) =>
        // past a pre-release tag like v1.2.3-rc.1 => still heading towards 1.2.3
        s"$major.$minor.$patch-SNAPSHOT"
      case SemverTagRegex(major, minor, patch, suffix) if suffix.isEmpty =>
        // exactly on a semver tag, clean working tree
        if snapshot then s"$major.$minor.${patch.toInt + 1}-SNAPSHOT"
        else s"$major.$minor.$patch"
      case SemverTagRegex(major, minor, patch, _) if snapshot =>
        // on or after a pre-release tag like v1.2.3-RC1 => still heading towards 1.2.3
        s"$major.$minor.$patch-SNAPSHOT"
      case SemverTagRegex(major, minor, patch, suffix) =>
        // tag with pre-release suffix like v1.2.3-RC1
        s"$major.$minor.$patch$suffix"
      case _ =>
        // non-semver tag or unexpected format
        DefaultVersion
    }
}

