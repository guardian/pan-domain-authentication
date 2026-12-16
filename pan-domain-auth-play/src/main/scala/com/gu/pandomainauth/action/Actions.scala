package com.gu.pandomainauth.action

import com.gu.pandomainauth.*
import com.gu.pandomainauth.internal.{PlayFrameworkAdapter, RetryingFutureCache}
import com.gu.pandomainauth.internal.planning.AuthStatusFromRequest
import com.gu.pandomainauth.model.*
import com.gu.pandomainauth.oauth.{DiscoveryDocument, OAuthCallbackPlanner, OAuthInteractions}
import com.gu.pandomainauth.service.*
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.*
import org.slf4j.LoggerFactory
import play.api.libs.ws.WSClient
import play.api.mvc.*
import play.api.mvc.Results.*

import java.net.URI
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Failure

class UserRequest[A](val user: User, request: Request[A]) extends WrappedRequest[A](request)

case class PandomainCookie(cookie: Cookie, forceExpiry: Boolean)

trait AuthActions {
  private val logger = LoggerFactory.getLogger(this.getClass)

  trait AuthenticationAction extends ActionBuilder[UserRequest, AnyContent] {

    def authenticateRequest(request: RequestHeader)(produceResultGivenAuthedUser: User => Future[Result]): Future[Result]

    override def invokeBlock[A](request: Request[A], block: (UserRequest[A]) => Future[Result]): Future[Result] =
      authenticateRequest(request)(user => block(new UserRequest(user, request)))

  }

  /**
    * Play application components that you must provide in order to use AuthActions
    */
  def wsClient: WSClient
  def controllerComponents: ControllerComponents
  val panDomainSettings: PanDomainAuthSettingsRefresher

  implicit val pageRequestAdapter: WebFrameworkAdapter.RequestAdapter[RequestHeader] = (req: RequestHeader) => PageRequest(
    URI.create(req.uri),
    req.cookies.map(c => c.name -> c.value).toMap
  )

  private lazy val system: String = panDomainSettings.system
  private lazy val domain: String = panDomainSettings.domain

  private def settings: PanDomainAuthSettings = panDomainSettings.settings

  // Vals that read members provided by the implementing class must be lazy, as the trait body is
  // initialised before the implementing class's body has run.
  implicit lazy val authStatusFromRequest: AuthStatusFromRequest =
    AuthStatusFromRequest(panDomainSettings, SystemAuthorisation(system, validateUser, cacheValidation))
  
  private implicit lazy val ec: ExecutionContext = controllerComponents.executionContext

  /**
    * Returns true if the authed user is valid in the implementing system (meets your multifactor requirements, you recognise the email etc.).
    *
    * If your implementing application needs to audit logins / register new users etc then this ia also the place to do it (although in this case
    * you should strongly consider setting cacheValidation to true).
    *
    * @param authedUser
    * @return true if the user is valid in your app
    */
  def validateUser(authedUser: AuthenticatedUser): Boolean

  /**
    * By default the validity of the user is checked every request. If your validateUser implementation is expensive or has side effects you
    * can override this to true and validity will only be checked the first time the user visits your app after their login is established.
    *
    * Note the cache is invalidated after the user's session is re-established with the OAuth provider.
    *
    * @return true if you want to only check the validity of the user once for the lifetime of the user's auth session
    */
  def cacheValidation: Boolean = false

  /**
    * The auth callback url. This is where the OAuth provider will send the user after authentication.
    * This action on should invoke processOAuthCallback
    *
    * @return
    */
  def authCallbackUrl: String

  /**
    * Application name used for initialising Google API clients for directory group checking
    */
  lazy val applicationName: String = s"pan-domain-authentication-$system"

  private lazy val oAuthHttpClient = new PlayImplOfOAuthHttpClient(wsClient)

  /**
   * The Discovery Document is fetched in the background when first needed. Until a fetch succeeds,
   * Google's well-known endpoints are used instead, so users can still log in. A failed fetch is retried
   * the next time the Discovery Document is needed (ie on the next login).
   */
  private lazy val fetchedDiscoveryDocument: RetryingFutureCache[DiscoveryDocument] = new RetryingFutureCache(() =>
    DiscoveryDocument.fetch(oAuthHttpClient, URI.create(settings.oAuthSettings.discoveryDocumentUrl)).andThen {
      case Failure(e) => logger.warn("Failed to fetch OAuth Discovery Document, using Google defaults until a retry succeeds", e)
    }
  )

  /**
   * Only created when first needed (ie when a user logs in), as creating it loads a key from S3.
   */
  lazy val multifactorChecker: Option[Google2FAGroupChecker] = settings.google2FAGroupSettings.map {
    new Google2FAGroupChecker(_, panDomainSettings.s3BucketLoader, applicationName)
  }

  private lazy val cookieResponses: CookieResponses = CookieResponses(panDomainSettings)

  lazy val pageEndpointAuth: EndpointAuth.Page[RequestHeader, Result, Future] = new PageEndpointAuth(
    PagePlanners(
      panDomainSettings,
      OAuthInteractions.AppSpecifics(oAuthHttpClient, URI.create(authCallbackUrl)),
      settings.google2FAGroupSettings.map { _ =>
        TwoFactorAuthChecker.wrapBlocking(TwoFactorAuthChecker.deferredUntilFirstUse(multifactorChecker.get))
      },
      () => fetchedDiscoveryDocument.latestSuccess().getOrElse(DiscoveryDocument.GoogleDefaults)
    ),
    PlayFrameworkAdapter.responseModifier,
    new PlayFrameworkAdapter.PageResponses {
      override def handleNotAuthorised(authenticatedUser: AuthenticatedUser): Result =
        showUnauthedMessage(invalidUserMessage(authenticatedUser.user))

      override def handleBadOAuthCallback(payloadFailure: OAuthCallbackPlanner.PayloadFailure): Result = 
        BadRequest(s"Bad OAuth callback: $payloadFailure")
    },
    cookieResponses,
    () => showUnauthedMessage("logged out")
  )
  
  /**
    * invoked when the user is not logged in a can't be authed - this may be when the user is not valid in yur system
    * or when they have explicitly logged out.
    *
    * Override this to add a logged out screen and display maeesages for your app. The default implementation is
    * to ust return a 403 response
    *
    * @param message
    * @param request
    * @return
    */
  def showUnauthedMessage(message: String): Result = {
    logger.info(message)
    Forbidden
  }

  /**
    * Generates the message shown to the user when user validation fails. override this to add a custom error message
    *
    * @param claimedAuth
    * @return
    */
  def invalidUserMessage(user: com.gu.pandomainauth.model.User) = s"user ${user.email} not valid for $system"

  def processOAuthCallback()(implicit request: RequestHeader): Future[Result] =
    pageEndpointAuth.processOAuthCallback(request)

  def processLogout(implicit request: RequestHeader) = pageEndpointAuth.processLogout()

  /**
    * Action that ensures the user is logged in and validated.
    *
    * This action is for page load type requests where it is possible to send the user for auth
    * and for them to interact with the auth provider. For API / XHR type requests use the APIAuthAction
    *
    * if the user is not authed or the auth has expired they are sent for authentication
    */
  object AuthAction extends AuthenticationAction {

    override def parser: BodyParser[AnyContent]               = AuthActions.this.controllerComponents.parsers.default
    override protected def executionContext: ExecutionContext = AuthActions.this.controllerComponents.executionContext
    
    def authenticateRequest(request: RequestHeader)(produceResultGivenAuthedUser: User => Future[Result]): Future[Result] =
      pageEndpointAuth.authenticateRequest(request)(produceResultGivenAuthedUser)
  }

  /**
    * Action that ensures the user is logged in and validated.
    *
    * This action is for API / XHR type requests where the user can't be sent to the auth provider for auth. In the
    * cases where the auth is not valid response codes are sent to the requesting app and the javascript that initiated
    * the request should handle these appropriately
    *
    * If the user is not authed then a 401 response is sent, if the auth has expired then a 419 response is sent, if
    * the user is authed but not allowed to perform the action a 403 is sent
    *
    * If the user is authed or has an expiry extension, a 200 is sent
    *
    */
  object APIAuthAction extends AbstractApiAuthAction

  /**
    * Abstraction for API auth actions allowing custom results for the different error scenarios - override
    * `apiResponses` to customise them.
    */
  trait AbstractApiAuthAction extends AuthenticationAction {

    override def parser: BodyParser[AnyContent]               = AuthActions.this.controllerComponents.parsers.default
    override protected def executionContext: ExecutionContext = AuthActions.this.controllerComponents.executionContext

    /**
      * Produces the response when access is denied - 401 (not authenticated, or invalid cookie), 419 (auth expired) or
      * 403 (not authorised). Any cookie changes Panda needs (eg wiping an invalid auth cookie) are applied afterwards.
      */
    def apiResponses: ApiResponseAdapter[Result] = PlayFrameworkAdapter.ApiResponses

    lazy val apiEndpointAuth: EndpointAuth[RequestHeader, Result, Future] =
      ApiEndpointAuth(PlayFrameworkAdapter.responseModifier, apiResponses, cookieResponses)

    def authenticateRequest(request: RequestHeader)(produceResultGivenAuthedUser: User => Future[Result]): Future[Result] =
      apiEndpointAuth.authenticateRequest(request)(produceResultGivenAuthedUser)
  }
}
