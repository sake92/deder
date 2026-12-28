package ba.sake.deder.webdashboard.server

import java.net.URI
import scala.util.Try
import ba.sake.sharaf.*
import sttp.model.StatusCode

/** Rejects POST requests that other websites make through the user's browser: they could run tasks, and so start apps, on
  * the user's machine. Requests from outside of a browser (e.g. curl) have none of these headers and are allowed.
  */
class SameOriginHandler(next: SharafHandler) extends SharafHandler:

  override def handle(context: RequestContext): Response[?] =
    if context.params.method == HttpMethod.POST && !isSameOrigin(context.request) then
      Response.withStatus(StatusCode.Forbidden).withBody("Cross-origin request rejected")
    else next.handle(context)

  private def isSameOrigin(request: Request): Boolean =
    def header(name: String) = request.headers.get(HttpString(name)).flatMap(_.headOption)
    header("Sec-Fetch-Site") match
      case Some(site) => site == "same-origin" || site == "none"
      case None =>
        header("Origin").forall { origin =>
          val authority = Try(Option(URI(origin).getRawAuthority)).toOption.flatten
          authority.isDefined && authority == header("Host")
        }
