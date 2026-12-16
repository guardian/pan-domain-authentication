package com.gu.pandomainauth.action

import com.gu.pandomainauth.PanDomainAuthSettingsRefresher
import com.gu.pandomainauth.model.AuthenticatedUser
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.ws.WSClient
import play.api.mvc.ControllerComponents

class AuthActionsTest extends AnyFreeSpec with Matchers {

  /**
   * Members overridden with plain vals in the class body are still null while the AuthActions trait
   * is being initialised, so AuthActions must not use them until after construction.
   */
  class AuthActionsWithMembersDefinedInClassBody extends AuthActions {
    override val wsClient: WSClient = null
    override val controllerComponents: ControllerComponents = null
    override val panDomainSettings: PanDomainAuthSettingsRefresher = null
    override val authCallbackUrl: String = "https://example.com/oauthCallback"
    override val cacheValidation: Boolean = true

    override def validateUser(authedUser: AuthenticatedUser): Boolean = true
  }

  "AuthActions" - {
    "can be constructed when the implementing class defines its members as vals in the class body" in {
      noException should be thrownBy new AuthActionsWithMembersDefinedInClassBody
    }
  }
}
