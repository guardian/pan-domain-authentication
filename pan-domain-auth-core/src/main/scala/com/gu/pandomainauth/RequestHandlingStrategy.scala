package com.gu.pandomainauth

import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.internal.planning.*
import com.gu.pandomainauth.internal.planning.ApiEndpoint.{AuthAccepted, AuthExpired, CredentialRefreshing, NoAuthentication, WipeAuthCookie}
import com.gu.pandomainauth.model.*
import com.gu.pandomainauth.oauth.{OAuthState, OAuthUrl}

import java.net.URI


object PageEndpointAuthStatusHandler {
  /**
   * A cookie key that stores the target URL that was being accessed when redirected for authentication.
   * Takes the login attempt's session ID to allow multiple tabs to reauth concurrently without conflict.
   */
  def loginOriginKey(sessionId: String): CookieChanges.NameAndDomain =
    CookieChanges.NameAndDomain(s"panda-loginOriginUrl-$sessionId", None)
  /*
   * Cookie key containing an anti-forgery token; helps to validate that the oauth callback arrived in response to the correct oauth request.
   * Takes the login attempt's session ID to allow multiple tabs to reauth concurrently without conflict.
   */
  def antiForgeryKey(sessionId: String): CookieChanges.NameAndDomain =
    CookieChanges.NameAndDomain(s"panda-antiForgeryToken-$sessionId", None)
  /*
   * Cookie that will make panda behave as if the cookie has expired.
   * NOTE: This cookie is for debugging only! It should _not_ be set by any application code to expire the cookie!! Use the `processLogout` action instead!!
   */
  val FORCE_EXPIRY_KEY: CookieChanges.NameAndDomain = CookieChanges.NameAndDomain("panda-forceExpiry", None)

  def temporaryCookiesUsedForOAuth(sessionId: String): Set[CookieChanges.NameAndDomain] =
    Set(loginOriginKey(sessionId), antiForgeryKey(sessionId), FORCE_EXPIRY_KEY)
}

class PageEndpointAuthStatusHandler(oAuthUrl: OAuthUrl)
  extends AuthStatusHandler[PageEndpoint.RespType, PageEndpoint.RespMod] {

  private def redirectForAuth(requestUri: URI, loginHintEmail: Option[String] = None, wipeAuthCookie: Boolean = false): Plan[PageEndpoint.RespType, PageEndpoint.RespMod] = {
    val oAuthState = OAuthState.generate()
    Plan(
      Redirect(oAuthUrl.uriOfOAuthProvider(oAuthState, loginHintEmail)),
      Some(PageEndpoint.PrepareForOAuth(requestUri, oAuthState, wipeAuthCookie))
    )
  }

  override def planForAuthStatus(requestUrl: URI, authPersistenceStatus: AuthPersistenceStatus): Plan[PageEndpoint.RespType, PageEndpoint.RespMod] =
    authPersistenceStatus.effectiveAuthStatus match {
      case NotAuthenticated => redirectForAuth(requestUrl)
      case InvalidCookie(_) => redirectForAuth(requestUrl, wipeAuthCookie = true)
      case stale: StaleUserAuthentication => redirectForAuth(requestUrl, loginHintEmail = Some(stale.authedUser.user.email))
      case com.gu.pandomainauth.model.NotAuthorized(authedUser) => Plan(com.gu.pandomainauth.internal.planning.NotAuthorized(authedUser))
      case Authenticated(authedUser) => Plan(AllowAccess(authedUser.user),
        Option.when(authPersistenceStatus.hasUnpersistedSystemAuthorisations)(PersistAuth(authedUser))
      )
    }
}

object ApiEndpointAuthStatusHandler extends AuthStatusHandler[ApiEndpoint.RespType, ApiEndpoint.RespMod] {
  
  def planForAuthStatus(requestUrl: URI, authPersistenceStatus: AuthPersistenceStatus): Plan[ApiEndpoint.RespType, ApiEndpoint.RespMod] = authPersistenceStatus.effectiveAuthStatus match {
    case Expired(_) => Plan(AuthExpired)
    case NotAuthenticated => Plan(NoAuthentication)
    case InvalidCookie(_) => Plan(NoAuthentication, Some(WipeAuthCookie))
    case com.gu.pandomainauth.model.NotAuthorized(_) => Plan(ApiEndpoint.NotAuthorized)
    case acceptable: AcceptableAuthForApiRequests =>
      Plan(AllowAccess(acceptable.authedUser.user), Some(AuthAccepted(
        CredentialRefreshing(suggest = acceptable.shouldBeRefreshed),
        persistAuth = Option.when(authPersistenceStatus.hasUnpersistedSystemAuthorisations)(PersistAuth(acceptable.authedUser))
      )))
  }
}
