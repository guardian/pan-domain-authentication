package com.gu.pandomainauth.internal.planning

import com.gu.pandomainauth.model.{Authenticated, AuthenticatedUser, CookieSettings, GracePeriod, User}
import com.gu.pandomainauth.service.CookieUtils.generateCookieData
import com.gu.pandomainauth.service.CryptoConf.SigningAndVerification
import com.gu.pandomainauth.service.KeyPair
import com.gu.pandomainauth.{CookieReader, PageRequest, SystemAuthorisation}
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.Inside

import java.net.URI
import java.security.KeyPairGenerator
import java.time.Instant
import java.time.temporal.ChronoUnit.{HOURS, MINUTES}

class AuthStatusFromRequestTest extends AnyFreeSpec with Matchers with Inside {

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
}
