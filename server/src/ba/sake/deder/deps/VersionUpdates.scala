package ba.sake.deder.deps

import ba.sake.tupson.JsonRW

/** The newest version in each group that is newer than the current one. */
case class AvailableUpdates(patch: Option[String], minor: Option[String], major: Option[String]) derives JsonRW {
  def isEmpty: Boolean = patch.isEmpty && minor.isEmpty && major.isEmpty
}

/** Finds newer versions of a dependency, grouped like sbt-updates: a patch update keeps the major and minor version, a
  * minor update keeps the major, and a major update changes it. For a library on the Scala 3 LTS line, the patch group
  * is the LTS update.
  */
object VersionUpdates {

  private val PreReleaseToken = "(snapshot|nightly|alpha|beta|rc|cr|m|milestone|preview|pre|ea|dev)\\d*".r

  /** `1.0.0-RC1`, `1.0.0-M2`, `2.0.0-alpha.1`, `1.0-SNAPSHOT`, ... but not `33.0.0-jre` or `1.0.0.Final`. */
  def isPreRelease(version: String): Boolean =
    version.toLowerCase.split("[.\\-+_]").exists(PreReleaseToken.matches)

  def find(current: String, available: Seq[String]): AvailableUpdates = {
    val allowPreReleases = isPreRelease(current)
    val (currentMajor, currentMinor) = majorMinor(current)
    val newer = available.distinct.filter { version =>
      coursierapi.Version.compare(version, current) > 0 &&
      (allowPreReleases || !isPreRelease(version)) &&
      !isDateLike(version, current)
    }
    def newest(versions: Seq[String]): Option[String] =
      versions.sortWith((a, b) => coursierapi.Version.compare(a, b) < 0).lastOption
    val (sameMajor, otherMajor) = newer.partition(v => majorMinor(v)._1 == currentMajor)
    val (sameMinor, otherMinor) = sameMajor.partition(v => majorMinor(v)._2 == currentMinor)
    AvailableUpdates(patch = newest(sameMinor), minor = newest(otherMinor), major = newest(otherMajor))
  }

  /** Leading numeric parts, `0` when missing: `1.2` is `(1, 2)`, `3-RC1` is `(3, 0)`. */
  private def majorMinor(version: String): (Long, Long) = {
    val numbers = version.split("[.\\-+_]").iterator.map(_.toLongOption).takeWhile(_.isDefined).flatten.toSeq
    (numbers.headOption.getOrElse(0L), numbers.lift(1).getOrElse(0L))
  }

  /** Old artifacts with dates for versions, e.g. commons-io `20030203.000550`, sort after `2.18.0`. Skip them unless the
    * current version is one too.
    */
  private def isDateLike(version: String, current: String): Boolean = {
    def dateLike(v: String) = majorMinor(v)._1 >= 10_000_000L
    dateLike(version) && !dateLike(current)
  }
}
