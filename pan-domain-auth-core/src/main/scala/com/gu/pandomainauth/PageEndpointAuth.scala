package com.gu.pandomainauth

import cats.*
import cats.syntax.all.*
import com.gu.pandomainauth.internal.planning.OAuthCallbackEndpoint.BadOAuthCallback
import com.gu.pandomainauth.internal.planning.{AuthPlanner, AuthStatusFromRequest, NotAuthorized, PageEndpoint, Redirect, WithholdAccess}
import com.gu.pandomainauth.oauth.*
import com.gu.pandomainauth.service.{Google2FAGroupChecker, TwoFactorAuthChecker}
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.*

import java.net.URI


case class PagePlanners[F[_] : Monad](
  auth: AuthPlanner[PageEndpoint.RespType, PageEndpoint.RespMod],
  oAuthCallback: OAuthCallbackPlanner[F]
)

object PagePlanners {
  def apply[F[_] : Monad](
                           oAuth: OAuthInteractions[F], twoFactorAuthChecker: Option[TwoFactorAuthChecker[F]]
                         )(implicit authStatus: AuthStatusFromRequest): PagePlanners[F] = PagePlanners(
    new AuthPlanner(new PageEndpointAuthStatusHandler(oAuth.providerUrl)),
    new OAuthCallbackPlanner(oAuth.codeToUser, twoFactorAuthChecker)
  )

  def apply[F[_] : Monad](
                           settingsRefresher: PanDomainAuthSettingsRefresher,
                           appSpecifics: OAuthInteractions.AppSpecifics[F],
                           twoFactorAuthChecker: Option[TwoFactorAuthChecker[F]],
                           discoveryDocument: () => DiscoveryDocument
                         )(implicit authStatus: AuthStatusFromRequest): PagePlanners[F] =
    PagePlanners(
      OAuthInteractions(settingsRefresher.system, settingsRefresher.settings.oAuthSettings, appSpecifics, discoveryDocument),
      twoFactorAuthChecker
    )

  /**
   * Everything needed for an app that makes blocking HTTP calls (eg a Servlet/Scalatra app) - the Discovery
   * Document is fetched when first needed, and the Google 2FA group check (if the Panda settings configure one)
   * is only set up on the first login.
   *
   * @param appName used for initialising Google API clients for 2FA group checking
   */
  def forBlockingApp(
    settingsRefresher: PanDomainAuthSettingsRefresher,
    oAuthHttpClient: OAuthHttpClient[Id],
    authCallbackUrl: URI,
    appName: String
  )(implicit authStatus: AuthStatusFromRequest): PagePlanners[Id] = PagePlanners[Id](
    settingsRefresher,
    OAuthInteractions.AppSpecifics(oAuthHttpClient, authCallbackUrl),
    Google2FAGroupChecker.deferredFor(settingsRefresher, appName),
    DiscoveryDocument.blockingCache(oAuthHttpClient, URI.create(settingsRefresher.settings.oAuthSettings.discoveryDocumentUrl))
  )
}

class PageEndpointAuth[Req: RequestAdapter, Resp, F[_] : Monad](
  pagePlanners: PagePlanners[F],
  responseModifier: ResponseModifier[Resp],
  responseAdapter: WebFrameworkAdapter.PageResponseAdapter[Resp],
  cookieResponses: CookieResponses,
  logoutResponse: () => Resp
) extends AbstractEndpointAuth[Req, PageEndpoint.RespType, PageEndpoint.RespMod, Resp, F](cookieResponses.pageEndpoint, responseModifier, pagePlanners.auth)
  with EndpointAuth.Page[Req, Resp, F] {

  override def handleWithholdAccess(pandaResp: PageEndpoint.RespType with WithholdAccess): Resp = pandaResp match {
    case NotAuthorized(authenticatedUser) => responseAdapter.handleNotAuthorised(authenticatedUser)
    case Redirect(uri) => responseAdapter.handleRedirect(uri)
  }

  def processOAuthCallback(request: Req): F[Resp] = for {
    plan <- pagePlanners.oAuthCallback.planFor(request.asPandaRequest)
  } yield {
    val resp = plan.respType match {
      case NotAuthorized(authenticatedUser) => responseAdapter.handleNotAuthorised(authenticatedUser)
      case Redirect(uri) => responseAdapter.handleRedirect(uri)
      case BadOAuthCallback(payloadFailure) => responseAdapter.handleBadOAuthCallback(payloadFailure)
    }
    
    plan.respMod.fold(resp)(respMod => responseModifier(cookieResponses.oAuthCallbackEndpoint(respMod))(resp))
  }
  
  def processLogout(): Resp = modifyResponseWith(PageEndpoint.Logout)(logoutResponse())

}



