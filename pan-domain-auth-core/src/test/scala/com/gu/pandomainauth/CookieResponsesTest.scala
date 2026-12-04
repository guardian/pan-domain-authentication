package com.gu.pandomainauth

import com.gu.pandomainauth.PageEndpointAuthStatusHandler.{ANTI_FORGERY_KEY, LOGIN_ORIGIN_KEY}
import com.gu.pandomainauth.internal.planning.PageEndpoint.PrepareForOAuth
import com.gu.pandomainauth.model.CookieSettings
import org.scalatest.OptionValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI

class CookieResponsesTest extends AnyFreeSpec with Matchers with OptionValues {

  private val responses: CookieResponses = new CookieResponses(
    cookieSettings = CookieSettings("cookie-name???"),
    signing = () => ???,
    system = "system???",
    domain = "domain???"
  )

  private val returnUrl = URI.create("https://example.com/search?q=a+b&tag=c%2Bd%26e;f")

  private def cookiesSetFor(prepareForOAuth: PrepareForOAuth): Map[String, String] =
    responses.pageEndpoint(prepareForOAuth).cookies.value.setSessionCookies.map {
      case (nameAndDomain, value) => nameAndDomain.name -> value
    }

  "Return url" - {
    "should be URL-encoded before it's stored to a cookie" in {
      val cookieValue = cookiesSetFor(PrepareForOAuth(returnUrl, "my-anti-forgery-token"))(LOGIN_ORIGIN_KEY.name)

      cookieValue shouldBe "https%3A%2F%2Fexample.com%2Fsearch%3Fq%3Da%2Bb%26tag%3Dc%252Bd%2526e%3Bf"
    }

    "should survive a round trip through the cookie unchanged" in {
      val pageRequest = PageRequest(URI.create("https://example.com/oauthCallback"), cookiesSetFor(PrepareForOAuth(returnUrl, "token")))

      URI.create(pageRequest.getUrlDecodedCookie(LOGIN_ORIGIN_KEY.name).value) shouldBe returnUrl
    }
  }

  "Anti-forgery token" - {
    "should survive a round trip through the cookie unchanged" in {
      val token = "abc+def/ghi=="
      val pageRequest = PageRequest(URI.create("https://example.com/oauthCallback"), cookiesSetFor(PrepareForOAuth(returnUrl, token)))

      pageRequest.getUrlDecodedCookie(ANTI_FORGERY_KEY.name).value shouldBe token
    }
  }
}
