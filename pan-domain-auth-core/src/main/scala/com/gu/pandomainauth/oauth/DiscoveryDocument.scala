package com.gu.pandomainauth.oauth

import cats.{Id, Monad}
import cats.syntax.all.*
import org.slf4j.LoggerFactory
import upickle.default.*
import upickle.implicits.key

import java.net.URI
import scala.util.control.NonFatal

case class DiscoveryDocument(
  @key("authorization_endpoint") authorizationEndpoint: URI,
  @key("token_endpoint") tokenEndpoint: URI,
  @key("userinfo_endpoint") userinfoEndpoint: URI
)

object DiscoveryDocument {
  implicit val discoveryDocumentRW: ReadWriter[DiscoveryDocument] = {
    implicit val uriRW: ReadWriter[URI] = readwriter[String].bimap[URI](_.toString, URI.create)

    macroRW[DiscoveryDocument]
  }

  /**
   * Google's long-standing endpoints, for use while a fetched Discovery Document is unavailable (eg if the
   * initial fetch failed, or is still in progress) - so that users can still log in.
   */
  val GoogleDefaults: DiscoveryDocument = DiscoveryDocument(
    authorizationEndpoint = URI.create("https://accounts.google.com/o/oauth2/v2/auth"),
    tokenEndpoint = URI.create("https://oauth2.googleapis.com/token"),
    userinfoEndpoint = URI.create("https://openidconnect.googleapis.com/v1/userinfo")
  )

  /**
   * Google's documentation suggests that the Discovery Document should be fetched and cached
   * with a cache-duration respecting the HTTP response headers:
   *
   * "Standard HTTP caching headers are used and should be respected."
   * https://developers.google.com/identity/openid-connect/openid-connect#discovery
   *
   * In truth, there's probably no harm in fetching the Discovery Document once, and using it for
   * the duration of the app server's lifetime, given that we at the Guardian frequently redeploy
   * our services. Callers should fall back to [[GoogleDefaults]] if the fetch fails.
   */
  def fetch[F[_] : Monad](httpClient: OAuthHttpClient[F], uri: URI): F[DiscoveryDocument] =
    httpClient.httpGet(uri, httpHeaders = Map.empty).map(read[DiscoveryDocument](_))

  /**
   * For apps that make blocking HTTP calls: fetches the Discovery Document when it's first needed (ie on the
   * first login) and keeps it. Only one fetch can run at a time; cached reads don't take the lock.
   * If a fetch fails, [[GoogleDefaults]] are used, and the fetch is retried the next time the Discovery Document is needed.
   */
  def blockingCache(httpClient: OAuthHttpClient[Id], uri: URI): () => DiscoveryDocument = new (() => DiscoveryDocument) {
    private val logger = LoggerFactory.getLogger(classOf[DiscoveryDocument])

    @volatile private var fetched: Option[DiscoveryDocument] = None

    override def apply(): DiscoveryDocument = fetched.getOrElse {
      synchronized {
        fetched.getOrElse {
          try {
            val document = fetch[Id](httpClient, uri)
            fetched = Some(document)
            document
          } catch {
            case NonFatal(e) =>
              logger.warn("Failed to fetch OAuth Discovery Document, using Google defaults until a retry succeeds", e)
              GoogleDefaults
          }
        }
      }
    }
  }
}
