package com.gu.pandomainauth

import cats.Id
import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.ResponseModification.CookieChanges.NameAndDomain
import com.gu.pandomainauth.internal.planning.AuthStatusFromRequest
import com.gu.pandomainauth.model.{Authenticated, AuthenticatedUser, CookieSettings, NotAuthenticated, OAuthSettings, User}
import com.gu.pandomainauth.oauth.OAuthCallbackPlanner.PayloadFailure
import com.gu.pandomainauth.oauth.{DiscoveryDocument, OAuthHttpClient, OAuthInteractions}
import com.gu.pandomainauth.service.CryptoConf.SigningAndVerification
import com.gu.pandomainauth.service.{CookieUtils, KeyPair}
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.{PageResponseAdapter, RequestAdapter, ResponseModifier}
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.security.KeyPairGenerator
import java.time.Instant
import java.time.temporal.ChronoUnit.HOURS

class PageEndpointAuthTest extends AnyFreeSpec with Matchers {

  case class StubResponse(body: String, modifications: Seq[ResponseModification] = Seq.empty)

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

  private val unusedHttpClient: OAuthHttpClient[Id] = new OAuthHttpClient[Id] {
    override def httpPost(uri: URI, bodyParams: Map[String, String]): String = fail("unexpected OAuth HTTP request")
    override def httpGet(uri: URI, httpHeaders: Map[String, String]): String = fail("unexpected OAuth HTTP request")
  }

  private val responseModifier: ResponseModifier[StubResponse] =
    (modifications: ResponseModification) => resp => resp.copy(modifications = resp.modifications :+ modifications)

  private val responseAdapter: PageResponseAdapter[StubResponse] = new PageResponseAdapter[StubResponse] {
    override def handleRedirect(redirect: URI): StubResponse = StubResponse(s"redirect to $redirect")
    override def handleNotAuthorised(authenticatedUser: AuthenticatedUser): StubResponse = StubResponse("not authorised")
    override def handleBadOAuthCallback(payloadFailure: PayloadFailure): StubResponse = StubResponse("bad callback")
  }

  private def pageEndpointAuthWithLogoutResponse(logoutResponse: () => StubResponse) = new PageEndpointAuth[PageRequest, StubResponse, Id](
    PagePlanners[Id](
      OAuthInteractions[Id](
        "composer",
        OAuthSettings("client-id", "client-secret", "https://example.com/discovery", organizationDomain = None),
        OAuthInteractions.AppSpecifics(unusedHttpClient, URI.create("https://example.com/oauthCallback")),
        () => DiscoveryDocument.GoogleDefaults
      ),
      twoFactorAuthChecker = None
    ),
    responseModifier,
    responseAdapter,
    new CookieResponses(cookieSettings, () => keys, system = "composer", domain = "example.com"),
    logoutResponse
  )

  "authStatusFor" - {
    val pageEndpointAuth = pageEndpointAuthWithLogoutResponse(() => StubResponse("logged out"))

    "should report a request with no auth cookie as not authenticated" in {
      pageEndpointAuth.authStatusFor(PageRequest(URI.create("/page"), cookies = Map.empty)) shouldBe NotAuthenticated
    }

    "should report a request with a valid auth cookie as authenticated, by that user" in {
      val user = AuthenticatedUser(User("Test", "User", "test.user@example.com", None), "composer", Set("composer"), Instant.now().plus(1, HOURS), multiFactor = true)
      val request = PageRequest(URI.create("/page"), cookies = Map("auth-cookie-name" -> CookieUtils.generateCookieData(user, keys)))

      pageEndpointAuth.authStatusFor(request) match {
        case Authenticated(authedUser) => authedUser.user shouldBe user.user
        case other => fail(s"Expected Authenticated, got $other")
      }
    }
  }

  "Page endpoint logout" - {
    "should only produce the app's logout response when a logout is actually processed, and afresh for each logout" in {
      var logoutResponsesProduced = 0
      val pageEndpointAuth = pageEndpointAuthWithLogoutResponse { () =>
        logoutResponsesProduced += 1
        StubResponse(s"logged out #$logoutResponsesProduced")
      }

      logoutResponsesProduced shouldBe 0

      pageEndpointAuth.processLogout().body shouldBe "logged out #1"
      pageEndpointAuth.processLogout().body shouldBe "logged out #2"
      logoutResponsesProduced shouldBe 2
    }

    "should wipe the auth cookie" in {
      val response = pageEndpointAuthWithLogoutResponse(() => StubResponse("logged out")).processLogout()

      response.modifications.flatMap(_.cookies) shouldBe Seq(
        CookieChanges(wipeCookies = Set(NameAndDomain("auth-cookie-name", Some("example.com"))))
      )
    }
  }
}
