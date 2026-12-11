package com.gu.pandomainauth.internal.planning

import com.gu.pandomainauth.model.{Authenticated, AuthenticatedUser, CookieSettings, GracePeriod, User}
import com.gu.pandomainauth.service.CookieUtils.generateCookieData
import com.gu.pandomainauth.service.CryptoConf.SigningAndVerification
import com.gu.pandomainauth.service.KeyPair
import com.gu.pandomainauth.internal.planning.ApiEndpoint.AuthAccepted
import com.gu.pandomainauth.{ApiEndpointAuthStatusHandler, CookieReader, PageEndpointAuthStatusHandler, PageRequest, SystemAuthorisation}
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.{Inside, OptionValues}

import java.net.URI
import java.security.KeyPairGenerator
import java.time.Instant
import java.time.temporal.ChronoUnit.{HOURS, MINUTES}

class AuthStatusFromRequestTest extends AnyFreeSpec with Matchers with Inside with OptionValues {

  private val keys = {
    val javaKeyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
    SigningAndVerification(KeyPair(javaKeyPair.getPublic, javaKeyPair.getPrivate), alsoAccepted = Seq.empty)
  }

  private def authStatusFromRequest(validateUser: AuthenticatedUser => Boolean = _ => true) = new AuthStatusFromRequest(
    new CookieReader(CookieSettings("auth-cookie-name"), () => keys),
    SystemAuthorisation("composer", validateUser, cacheValidation = true)
  )

  private def requestWithCookieFor(authenticatedIn: Set[String], expires: Instant = Instant.now().plus(1, HOURS)) = {
    val user = AuthenticatedUser(User("John", "Smith", "john.smith@example.com", None), "workflow", authenticatedIn, expires, multiFactor = true)
    PageRequest(URI.create("https://composer.example.com/"), Map("auth-cookie-name" -> generateCookieData(user, keys)))
  }

  "AuthStatusFromRequest" - {
    "for a user authorised in this system, but whose cookie doesn't record that yet" - {
      val status = authStatusFromRequest().authStatusFor(requestWithCookieFor(authenticatedIn = Set("workflow")))

      "should add this system to the user's authorisations" in {
        inside(status.effectiveAuthStatus) {
          case Authenticated(user) => user.authenticatedIn shouldBe Set("workflow", "composer")
        }
      }

      "should report that the cookie must be re-issued, to record this system" in {
        status.systemsAuthorisationsCurrentlyPersistedWithUser shouldBe Set("workflow")
        status.hasUnpersistedSystemAuthorisations shouldBe true
      }
    }

    "should do the same for a user in the grace period, as they're still allowed access by API endpoints" in {
      val status = authStatusFromRequest().authStatusFor(
        requestWithCookieFor(authenticatedIn = Set("workflow"), expires = Instant.now().minus(1, MINUTES))
      )

      inside(status.effectiveAuthStatus) {
        case GracePeriod(user) => user.authenticatedIn shouldBe Set("workflow", "composer")
      }
      status.hasUnpersistedSystemAuthorisations shouldBe true
    }

    "should not require the cookie to be re-issued if it already records this system" in {
      authStatusFromRequest().authStatusFor(requestWithCookieFor(authenticatedIn = Set("workflow", "composer")))
        .hasUnpersistedSystemAuthorisations shouldBe false
    }

    "should let `cacheValidation` skip `validateUser`, once the cookie records this system" in {
      authStatusFromRequest(validateUser = _ => fail("validateUser should not be called"))
        .authStatusFor(requestWithCookieFor(authenticatedIn = Set("workflow", "composer")))
        .effectiveAuthStatus shouldBe an[Authenticated]
    }

    "should not add this system for a user who isn't authorised in it" in {
      authStatusFromRequest(validateUser = _ => false).authStatusFor(requestWithCookieFor(authenticatedIn = Set("workflow")))
        .hasUnpersistedSystemAuthorisations shouldBe false
    }
  }

  "Planning a request, from a cookie that doesn't yet record this system" - {
    implicit val authStatus: AuthStatusFromRequest = authStatusFromRequest()
    val request = requestWithCookieFor(authenticatedIn = Set("workflow"))

    "should re-issue the auth cookie, recording this system, for a page endpoint" in {
      val plan = new AuthPlanner(new PageEndpointAuthStatusHandler((state, _) => URI.create(s"https://oauth.example.com/?state=${state.value}")))
        .planFor(request)

      inside(plan) {
        case Plan(AllowAccess(_), Some(PersistAuth(user, None))) => user.authenticatedIn shouldBe Set("workflow", "composer")
      }
    }

    "should re-issue the auth cookie, recording this system, for an API endpoint" in {
      val plan = new AuthPlanner(ApiEndpointAuthStatusHandler).planFor(request)

      inside(plan) {
        case Plan(AllowAccess(_), Some(AuthAccepted(_, Some(PersistAuth(user, None))))) =>
          user.authenticatedIn shouldBe Set("workflow", "composer")
      }
    }

    "should not re-issue the auth cookie once it records this system" in {
      val requestFromRecordedSystem = requestWithCookieFor(authenticatedIn = Set("workflow", "composer"))

      new AuthPlanner(new PageEndpointAuthStatusHandler((_, _) => URI.create("https://oauth.example.com/")))
        .planFor(requestFromRecordedSystem).respMod shouldBe None
      inside(new AuthPlanner(ApiEndpointAuthStatusHandler).planFor(requestFromRecordedSystem).respMod.value) {
        case AuthAccepted(_, persistAuth) => persistAuth shouldBe None
      }
    }
  }
}
