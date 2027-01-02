package ba.sake.deder.importing.common

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import scala.util.control.NonFatal

/** The version of the Deder config package for an imported project. */
object ConfigPackageVersion {

  // redirects to `releases/tag/v1.2.3`. Unlike the GitHub API, it has no low rate limit
  private val LatestReleaseUrl = "https://github.com/sake92/deder/releases/latest"

  private val Release = """\d+\.\d+\.\d+(?:-rc\.\d+)?""".r
  private val ReleaseTagUrl = """.*/releases/tag/v(\d+\.\d+\.\d+)""".r

  /** Only releases and release candidates have a published config package. */
  def isRelease(serverVersion: String): Boolean = serverVersion != null && Release.matches(serverVersion)

  /** The server's version if it is a release, else (early-access, local build) the latest release. None if that can't be
    * looked up.
    */
  def resolve(serverVersion: String, latestRelease: () => Option[String] = () => fetchLatestRelease()): Option[String] =
    if isRelease(serverVersion) then Some(serverVersion) else latestRelease()

  private[importing] def parseReleaseUrl(url: String): Option[String] = url match {
    case ReleaseTagUrl(version) => Some(version)
    case _                      => None
  }

  private def fetchLatestRelease(): Option[String] =
    try {
      val timeout = Duration.ofSeconds(10)
      val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout).build()
      try {
        val request = HttpRequest
          .newBuilder(URI.create(LatestReleaseUrl))
          .timeout(timeout)
          .method("HEAD", HttpRequest.BodyPublishers.noBody())
          .build()
        val location = client.send(request, HttpResponse.BodyHandlers.discarding()).headers().firstValue("Location")
        if location.isPresent then parseReleaseUrl(location.get) else None
      } finally client.close()
    } catch case NonFatal(_) => None
}
