package com.gu.pandomainauth

import com.gu.pandomainauth.internal.planning.PageEndpoint.*
import com.gu.pandomainauth.PageEndpointAuthStatusHandler.{antiForgeryKey, loginOriginKey, temporaryCookiesUsedForOAuth}
import com.gu.pandomainauth.CookieResponses.temporaryCookieUsedForOAuth
import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.ResponseModification.CookieChanges.CookieValue
import com.gu.pandomainauth.internal.planning.{ApiEndpoint, OAuthCallbackEndpoint, PageEndpoint, PersistAuth}
import com.gu.pandomainauth.model.CookieSettings
import com.gu.pandomainauth.service.CookieUtils.generateCookieData
import com.gu.pandomainauth.service.CryptoConf.Signing

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*

class CookieResponses(
  val cookieSettings: CookieSettings,
  signing: () => Signing,
  val system: String,
  domain: String
) {

  private val authCookie = CookieChanges.NameAndDomain(cookieSettings.cookieName, Some(domain))
  
  def pageEndpoint(respMod: PageEndpoint.RespMod): ResponseModification = ResponseModification(respMod match {
    case prepareForOAuth: PrepareForOAuth => CookieChanges(
      setCookies = Map(
        antiForgeryKey(prepareForOAuth.oAuthState.sessionId) -> temporaryCookieUsedForOAuth(prepareForOAuth.oAuthState.antiForgeryToken),
        loginOriginKey(prepareForOAuth.oAuthState.sessionId) -> temporaryCookieUsedForOAuth(prepareForOAuth.returnUrl.toString)
      ),
      wipeCookies = if (prepareForOAuth.wipeAuthCookie) Set(authCookie) else Set.empty
    )
    case persistAuth: PersistAuth => responseModificationFor(persistAuth)
    case Logout => CookieChanges(wipeCookies = Set(authCookie))
  })

  def oAuthCallbackEndpoint(respMod: OAuthCallbackEndpoint.RespMod): ResponseModification = ResponseModification(respMod match {
    case persistAuth: PersistAuth => responseModificationFor(persistAuth)
  })

  def apiEndpoint(respMod: ApiEndpoint.RespMod): ResponseModification = respMod match {
    case authAccepted: ApiEndpoint.AuthAccepted => ResponseModification(
      cookies = authAccepted.persistAuth.map(responseModificationFor),
      responseHeaders = ApiEndpoint.responseHeadersFor(authAccepted.credentialRefreshing)
    )
    case ApiEndpoint.WipeAuthCookie => ResponseModification(CookieChanges(wipeCookies = Set(authCookie)))
  }
  
  private def responseModificationFor(persistAuth: PersistAuth) = CookieChanges(
    setCookies = Map(authCookie -> CookieValue(generateCookieData(persistAuth.authenticatedUser, signing()))),
    wipeCookies = persistAuth.wipeTemporaryCookiesForOAuthSession.fold(Set.empty[CookieChanges.NameAndDomain])(temporaryCookiesUsedForOAuth)
  )
}

object CookieResponses {
  val TemporaryCookieMaxAge: FiniteDuration = 5.minutes // plenty of time for auth to complete

  /**
   * Temporary cookies are returned on the redirect back from the OAuth provider, so must be sent cross-site.
   * Their values are URL-encoded, as they're URL-decoded when read.
   */
  private def temporaryCookieUsedForOAuth(value: String): CookieValue =
    CookieValue(URLEncoder.encode(value, UTF_8), maxAge = Some(TemporaryCookieMaxAge), crossSite = true)

  def apply(settingsRefresher: PanDomainAuthSettingsRefresher): CookieResponses = new CookieResponses(
    settingsRefresher.settings.cookieSettings,
    () => settingsRefresher.settings.signingAndVerification,
    system = settingsRefresher.system, domain = settingsRefresher.domain
  )
}