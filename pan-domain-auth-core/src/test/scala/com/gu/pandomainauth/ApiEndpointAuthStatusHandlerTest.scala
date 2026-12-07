package com.gu.pandomainauth

import com.gu.pandomainauth.internal.planning.ApiEndpoint.{AuthAccepted, AuthExpired, CredentialRefreshing, NoAuthentication, WipeAuthCookie}
import com.gu.pandomainauth.internal.planning.{AllowAccess, ApiEndpoint, AuthPersistenceStatus, PersistAuth, Plan}
import com.gu.pandomainauth.model.*
import com.gu.pandomainauth.service.CookieUtils.CookieIntegrityFailure.SignatureNotValid
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.time.Instant

class ApiEndpointAuthStatusHandlerTest extends AnyFreeSpec with Matchers {
  val user: User = User("John", "Smith", "john.smith@example.com", None)
  val authedUser: AuthenticatedUser = AuthenticatedUser(user, "composer", Set("composer"), Instant.now(), multiFactor = true)

  val exampleApiRequestUrl: URI = URI.create("https://example.tool.co.uk/api/content")

  def planFor(authStatus: AuthenticationStatus): Plan[ApiEndpoint.RespType, ApiEndpoint.RespMod] =
    ApiEndpointAuthStatusHandler.planForAuthStatus(exampleApiRequestUrl, AuthPersistenceStatus(authStatus, Set("composer")))

  "API endpoints should" - {
    "respond 401 if the user is not authenticated" in {
      planFor(NotAuthenticated) shouldBe Plan(NoAuthentication)
      NoAuthentication.statusCode.code shouldBe 401
    }

    "respond 401, and wipe the auth cookie, if the auth cookie is invalid" in {
      planFor(InvalidCookie(SignatureNotValid)) shouldBe Plan(NoAuthentication, Some(WipeAuthCookie))
    }

    "respond 419 if the auth cookie has expired" in {
      planFor(Expired(authedUser)) shouldBe Plan(AuthExpired)
      AuthExpired.statusCode.code shouldBe 419
    }

    "respond 403 if the user is not authorised for this system" in {
      planFor(NotAuthorized(authedUser)) shouldBe Plan(ApiEndpoint.NotAuthorized)
      ApiEndpoint.NotAuthorized.statusCode.code shouldBe 403
    }

    "allow access, suggesting a credential refresh, if the auth cookie is in the grace period" in {
      planFor(GracePeriod(authedUser)) shouldBe Plan(AllowAccess(user), Some(AuthAccepted(CredentialRefreshing(suggest = true))))
    }

    "allow access, without suggesting a credential refresh, if the user is freshly authenticated" in {
      planFor(Authenticated(authedUser)) shouldBe Plan(AllowAccess(user), Some(AuthAccepted(CredentialRefreshing(suggest = false))))
    }

    "allow access, and persist a new auth cookie, if the user's authorisation in this system isn't in the cookie already" in {
      val userAuthorisedInThisSystem = authedUser.copy(authenticatedIn = Set("workflow", "composer"))

      ApiEndpointAuthStatusHandler.planForAuthStatus(exampleApiRequestUrl, AuthPersistenceStatus(
        Authenticated(userAuthorisedInThisSystem),
        systemsAuthorisationsCurrentlyPersistedWithUser = Set("workflow")
      )) shouldBe Plan(AllowAccess(user), Some(AuthAccepted(
        CredentialRefreshing(suggest = false),
        persistAuth = Some(PersistAuth(userAuthorisedInThisSystem))
      )))
    }
  }
}
