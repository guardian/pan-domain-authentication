package com.gu.pandomainauth.internal.planning

import com.gu.pandomainauth.*
import com.gu.pandomainauth.internal.*
import com.gu.pandomainauth.model.{AuthenticatedUser, User}
import com.gu.pandomainauth.oauth.OAuthCallbackPlanner.PayloadFailure
import com.gu.pandomainauth.oauth.OAuthState

import java.net.URI

trait AuthedEndpointResponse

sealed trait PageResponse extends AuthedEndpointResponse
sealed trait WithholdAccess
sealed trait OAuthCallbackResponse extends PageResponse

sealed trait EndpointType

case class AllowAccess(user: User) extends PageEndpoint.RespType with ApiEndpoint.RespType

object PageEndpoint extends EndpointType {
  sealed trait RespType extends AuthedEndpointResponse
  sealed trait RespMod

  case object Logout extends RespMod
  case class PrepareForOAuth(
    returnUrl: URI,
    oAuthState: OAuthState,
    wipeAuthCookie: Boolean = false
  ) extends RespMod
}

sealed trait PageOrOAuthCallbackWithholdAccess extends PageEndpoint.RespType with OAuthCallbackEndpoint.RespType with WithholdAccess

case class NotAuthorized(user: AuthenticatedUser) extends PageOrOAuthCallbackWithholdAccess
case class Redirect(uri: URI) extends PageOrOAuthCallbackWithholdAccess

/**
 * @param wipeTemporaryCookiesForOAuthSession if populated, the session ID of the completed login attempt, whose
 *                                            temporary OAuth cookies should be wiped
 */
case class PersistAuth(authenticatedUser: AuthenticatedUser, wipeTemporaryCookiesForOAuthSession: Option[String] = None) 
  extends PageEndpoint.RespMod with OAuthCallbackEndpoint.RespMod

object OAuthCallbackEndpoint extends EndpointType {
  sealed trait RespType extends AuthedEndpointResponse
  sealed trait RespMod

  /**
   * Denotes a bad OAuth-callback request
   */
  case class BadOAuthCallback(payloadFailure: PayloadFailure) extends OAuthCallbackEndpoint.RespType with WithholdAccess
}

object ApiEndpoint extends EndpointType {
  sealed trait RespType extends AuthedEndpointResponse
  sealed trait RespMod

  case class HttpStatusCode(code: Int, message: String)
  trait DisallowApiAccess extends RespType with WithholdAccess {
    val statusCode: HttpStatusCode
  }
  case object NotAuthorized extends DisallowApiAccess {
    val statusCode: HttpStatusCode =
      HttpStatusCode(403, "User is not authorized to use this tool")
  }
  case object NoAuthentication extends DisallowApiAccess {
    val statusCode: HttpStatusCode = 
      HttpStatusCode(401, "Missing auth cookie, or cookie with an integrity failure") // or 419, if they are expired & not acceptable?
  }

  case object AuthExpired extends DisallowApiAccess {
    val statusCode: HttpStatusCode =
      HttpStatusCode(419, "Auth cookie is expired")
  }

  case class CredentialRefreshing(suggest: Boolean)

  /**
   * Modifications for a response to an API request that has been allowed access.
   *
   * @param persistAuth if populated, the auth cookie should be re-issued - eg to record that the user is now
   *                    authorised in this system
   */
  case class AuthAccepted(credentialRefreshing: CredentialRefreshing, persistAuth: Option[PersistAuth] = None) extends RespMod

  /**
   * Remove an auth cookie that's unusable, eg because it failed an integrity check
   */
  case object WipeAuthCookie extends RespMod

  def responseHeadersFor(credentialRefreshing: CredentialRefreshing): Map[String, String] =
    Map("X-Panda-Should-Refresh-Credentials" -> credentialRefreshing.suggest.toString)
}
