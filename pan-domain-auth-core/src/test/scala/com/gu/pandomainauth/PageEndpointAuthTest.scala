package com.gu.pandomainauth

import cats.Id
import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.ResponseModification.CookieChanges.NameAndDomain
import com.gu.pandomainauth.internal.planning.AuthStatusFromRequest
import com.gu.pandomainauth.model.{CookieSettings, OAuthSettings, User}
import com.gu.pandomainauth.oauth.OAuthCallbackPlanner.PayloadFailure
import com.gu.pandomainauth.oauth.{DiscoveryDocument, OAuthHttpClient, OAuthInteractions}
import com.gu.pandomainauth.service.CryptoConf.SigningAndVerification
import com.gu.pandomainauth.service.KeyPair
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.{PageResponseAdapter, RequestAdapter, ResponseModifier}
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.security.KeyPairGenerator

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
    override def handleNotAuthorised(user: User): StubResponse = StubResponse("not authorised")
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
