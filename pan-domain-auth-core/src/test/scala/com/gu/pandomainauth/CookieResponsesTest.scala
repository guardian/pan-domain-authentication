package com.gu.pandomainauth

import com.gu.pandomainauth.PageEndpointAuthStatusHandler.{FORCE_EXPIRY_KEY, antiForgeryKey, loginOriginKey}
import com.gu.pandomainauth.ResponseModification.CookieChanges.NameAndDomain
import com.gu.pandomainauth.internal.planning.PageEndpoint.PrepareForOAuth
import com.gu.pandomainauth.internal.planning.{ApiEndpoint, PersistAuth}
import com.gu.pandomainauth.model.{AuthenticatedUser, CookieSettings, User}
import com.gu.pandomainauth.oauth.OAuthState
import com.gu.pandomainauth.service.CryptoConf.Signing
import org.scalatest.OptionValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.security.{KeyPairGenerator, PrivateKey}
import java.time.Instant
import scala.concurrent.duration.*

class CookieResponsesTest extends AnyFreeSpec with Matchers with OptionValues {

  private val responses: CookieResponses = new CookieResponses(
    cookieSettings = CookieSettings("auth-cookie-name"),
    signing = () => new Signing {
      override val activePrivateKey: PrivateKey = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate
    },
    system = "composer",
    domain = "example.com"
  )

  private val returnUrl = URI.create("https://example.com/search?q=a+b&tag=c%2Bd%26e;f")
  private val oAuthState = OAuthState("session1", "token")
  private val authCookie = NameAndDomain("auth-cookie-name", Some("example.com"))
  private val user = AuthenticatedUser(User("John", "Smith", "john.smith@example.com", None), "composer", Set("composer"), Instant.now().plusSeconds(60), multiFactor = true)

  private def cookiesSetFor(prepareForOAuth: PrepareForOAuth): Map[String, String] =
    responses.pageEndpoint(prepareForOAuth).cookies.value.setCookies.map {
      case (nameAndDomain, cookieValue) => nameAndDomain.name -> cookieValue.value
    }

  "Return url" - {
    "should be URL-encoded before it's stored to a cookie" in {
      val cookieValue = cookiesSetFor(PrepareForOAuth(returnUrl, oAuthState))(loginOriginKey("session1").name)

      cookieValue shouldBe "https%3A%2F%2Fexample.com%2Fsearch%3Fq%3Da%2Bb%26tag%3Dc%252Bd%2526e%3Bf"
    }

    "should survive a round trip through the cookie unchanged" in {
      val pageRequest = PageRequest(URI.create("https://example.com/oauthCallback"), cookiesSetFor(PrepareForOAuth(returnUrl, oAuthState)))

      URI.create(pageRequest.getUrlDecodedCookie(loginOriginKey("session1").name).value) shouldBe returnUrl
    }
  }

  "Anti-forgery token" - {
    "should survive a round trip through the cookie unchanged" in {
      val token = "abc+def/ghi=="
      val pageRequest = PageRequest(URI.create("https://example.com/oauthCallback"), cookiesSetFor(PrepareForOAuth(returnUrl, OAuthState("session1", token))))

      pageRequest.getUrlDecodedCookie(antiForgeryKey("session1").name).value shouldBe token
    }
  }

  "Temporary cookies used for OAuth" - {
    "should expire after 5 minutes, and be sent cross-site so they're returned on the redirect from the OAuth provider" in {
      val setCookies = responses.pageEndpoint(PrepareForOAuth(returnUrl, oAuthState)).cookies.value.setCookies

      setCookies.keySet shouldBe Set(loginOriginKey("session1"), antiForgeryKey("session1"))
      all(setCookies.values.map(_.maxAge)) shouldBe Some(5.minutes)
      all(setCookies.values.map(_.crossSite)) shouldBe true
    }

    "should be named after the login attempt's session, so concurrent logins in different tabs don't overwrite each other's cookies" in {
      val cookieNames = cookiesSetFor(PrepareForOAuth(returnUrl, OAuthState("abc123", "token"))).keySet

      cookieNames shouldBe Set("panda-loginOriginUrl-abc123", "panda-antiForgeryToken-abc123")
    }

    "should be wiped, for only the completed login attempt's session, once auth is persisted after the OAuth callback" in {
      val wipedCookies = responses.oAuthCallbackEndpoint(PersistAuth(user, wipeTemporaryCookiesForOAuthSession = Some("session1"))).cookies.value.wipeCookies

      wipedCookies shouldBe Set(loginOriginKey("session1"), antiForgeryKey("session1"), FORCE_EXPIRY_KEY)
    }

    "should not be wiped when auth is persisted outside of an OAuth callback" in {
      responses.pageEndpoint(PersistAuth(user)).cookies.value.wipeCookies shouldBe empty
    }
  }

  "Auth cookie" - {
    "should be a session cookie that is not sent cross-site" in {
      val setCookies = responses.pageEndpoint(PersistAuth(user)).cookies.value.setCookies

      setCookies(authCookie).maxAge shouldBe None
      setCookies(authCookie).crossSite shouldBe false
    }

    "should be wiped by an API endpoint when it's unusable" in {
      responses.apiEndpoint(ApiEndpoint.WipeAuthCookie).cookies.value.wipeCookies shouldBe Set(authCookie)
    }
  }
}
