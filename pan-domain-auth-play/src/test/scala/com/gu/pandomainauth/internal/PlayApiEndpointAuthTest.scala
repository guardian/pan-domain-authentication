package com.gu.pandomainauth.internal

import cats.Id
import com.gu.pandomainauth.internal.planning.AuthStatusFromRequest
import com.gu.pandomainauth.model.{AuthenticatedUser, CookieSettings, User}
import com.gu.pandomainauth.service.CookieUtils.{generateCookieData, parseCookieData}
import com.gu.pandomainauth.service.CryptoConf.SigningAndVerification
import com.gu.pandomainauth.service.KeyPair
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.RequestAdapter
import com.gu.pandomainauth.{ApiEndpointAuth, CookieReader, CookieResponses, PageRequest, SystemAuthorisation}
import org.scalatest.EitherValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import play.api.mvc.{DiscardingCookie, Result, Results}

import java.net.URI
import java.security.KeyPairGenerator
import java.time.Instant
import java.time.temporal.ChronoUnit.HOURS

/**
 * Exercises the whole chain for API endpoints - planning, reifying the plan into cookie changes, and applying
 * those changes to a Play `Result` - to check that the response actually sent to the browser is correct.
 */
class PlayApiEndpointAuthTest extends AnyFreeSpec with Matchers with EitherValues {

  private val cookieSettings = CookieSettings("auth-cookie-name")
  private val keys = {
    val javaKeyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
    SigningAndVerification(KeyPair(javaKeyPair.getPublic, javaKeyPair.getPrivate), alsoAccepted = Seq.empty)
  }

  private implicit val requestAdapter: RequestAdapter[PageRequest] = (req: PageRequest) => req
  private implicit val authStatusFromRequest: AuthStatusFromRequest = new AuthStatusFromRequest(
    new CookieReader(cookieSettings, () => keys),
    SystemAuthorisation("composer", validateUser = _ => true, cacheValidation = false)
  )

  private val apiEndpointAuth = ApiEndpointAuth[PageRequest, Result, Id](
    PlayFrameworkAdapter.responseModifier,
    PlayFrameworkAdapter.ApiResponses,
    new CookieResponses(cookieSettings, () => keys, system = "composer", domain = "example.com")
  )

  private def responseTo(cookies: Map[String, String]): Result =
    apiEndpointAuth.authenticateRequest(PageRequest(URI.create("https://example.com/api/content"), cookies)) { _ =>
      fail("access should not have been allowed")
    }

  private def validAuthCookieFor(authenticatedIn: Set[String]): (String, String) = "auth-cookie-name" -> generateCookieData(
    AuthenticatedUser(User("John", "Smith", "john.smith@example.com", None), "workflow", authenticatedIn, Instant.now().plus(1, HOURS), multiFactor = true),
    keys
  )

  private def allowedResponseTo(cookies: Map[String, String]): Result =
    apiEndpointAuth.authenticateRequest(PageRequest(URI.create("https://example.com/api/content"), cookies))(_ => Results.Ok)

  "Play API endpoints" - {
    "should allow access, re-issuing the auth cookie to record this system, if the cookie doesn't record it yet" in {
      val response = allowedResponseTo(Map(validAuthCookieFor(authenticatedIn = Set("workflow"))))

      response.header.status shouldBe 200
      val reissuedCookie = response.newCookies.find(_.name == "auth-cookie-name").getOrElse(fail("auth cookie was not re-issued"))
      reissuedCookie.domain shouldBe Some("example.com")
      parseCookieData(reissuedCookie.value, keys).value.authenticatedIn shouldBe Set("workflow", "composer")
    }

    "should allow access, without re-issuing the auth cookie, if the cookie already records this system" in {
      val response = allowedResponseTo(Map(validAuthCookieFor(authenticatedIn = Set("workflow", "composer"))))

      response.header.status shouldBe 200
      response.newCookies shouldBe empty
    }

    "should respond 401, discarding the auth cookie, if the auth cookie is invalid" in {
      val response = responseTo(Map("auth-cookie-name" -> "not-a-valid-panda-cookie"))

      response.header.status shouldBe 401
      response.newCookies shouldBe Seq(DiscardingCookie("auth-cookie-name", domain = Some("example.com"), secure = true).toCookie)
    }

    "should respond 401, without touching cookies, if there is no auth cookie" in {
      val response = responseTo(Map.empty)

      response.header.status shouldBe 401
      response.newCookies shouldBe empty
    }
  }
}
