package com.gu.pandomainauth

import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.ResponseModification.CookieChanges.{CookieValue, NameAndDomain}

import scala.concurrent.duration.FiniteDuration


/**
 * This class is a simple, concrete, framework-adapter-facing representation of changes that should be made to
 * the HTTP response. The fields are intentionally simple to facilitate the [[WebFramework]] adapter translating
 * them into its own response type.
 *
 * Contrast with the RespMod of the [[Plan]] class - where RespMod embodies higher-level concepts 
 * (like [[PageEndpoint.Logout]], or [[ApiEndpoint.AuthAccepted]]) that are easier
 * to write tests around.
 */
case class ResponseModification(
  cookies: Option[CookieChanges] = None,
  responseHeaders: Map[String, String] = Map.empty
) {
  /**
   * All the modifications as plain HTTP response headers, with cookie changes as `Set-Cookie` headers - for
   * web frameworks that don't have a suitable cookie type (eg `javax.servlet.http.Cookie` can't set `SameSite`).
   */
  def asHttpHeaders: Seq[(String, String)] =
    responseHeaders.toSeq ++ cookies.toSeq.flatMap(_.setCookieHeaders).map("Set-Cookie" -> _)
}

object ResponseModification {
  def apply(c: CookieChanges): ResponseModification = ResponseModification(cookies = Some(c))

  /**
   * The literal cookie-values Panda needs set & wiped.
   */
  case class CookieChanges(
    setCookies: Map[NameAndDomain, CookieValue] = Map.empty,
    wipeCookies: Set[NameAndDomain] = Set.empty
  ) {
    /**
     * The values of the `Set-Cookie` headers that make these changes. Cookies are wiped by setting them
     * empty, with `Max-Age=0`.
     */
    def setCookieHeaders: Seq[String] =
      setCookies.toSeq.map { case (nameAndDomain, cookieValue) =>
        CookieChanges.setCookieHeader(nameAndDomain, cookieValue.value, cookieValue.maxAge.map(_.toSeconds), cookieValue.crossSite)
      } ++ wipeCookies.toSeq.map(CookieChanges.setCookieHeader(_, "", maxAgeSeconds = Some(0), crossSite = false))
  }

  object CookieChanges {
    val NoChanges = CookieChanges()

    private def setCookieHeader(nameAndDomain: NameAndDomain, value: String, maxAgeSeconds: Option[Long], crossSite: Boolean): String = (
      Seq(s"${nameAndDomain.name}=$value", "Path=/") ++
        nameAndDomain.domain.map(domain => s"Domain=$domain") ++
        maxAgeSeconds.map(maxAge => s"Max-Age=$maxAge") ++
        Seq("Secure", "HttpOnly") ++
        Option.when(crossSite)("SameSite=None")
    ).mkString("; ")

    /**
     * @param maxAge    if populated, how long the browser should keep the cookie. If empty, the cookie is a session
     *                  cookie, kept until the browser is closed.
     * @param crossSite if true, the cookie should be sent on cross-site requests (ie `SameSite=None`), which is needed
     *                  for cookies that must be returned on the redirect back from the OAuth provider. If false,
     *                  leave `SameSite` unspecified.
     */
    case class CookieValue(value: String, maxAge: Option[FiniteDuration] = None, crossSite: Boolean = false)

    /**
     * @param domain if populated, the domain the cookie should be dropped on (eg gutools.co.uk). If empty, leave the
     *               cookie domain unspecified when creating the cookie - browsers interpret this as meaning that
     *               the cookie domain should be the exact domain of the site storing the cookie (eg composer.gutools.co.uk)
     *               ...this is appropriate for temporary OAuth-callback-related cookies.
     */
    case class NameAndDomain(name: String, domain: Option[String])
  }
}
