package com.gu.pandomainauth.oauth

import com.gu.pandomainauth.PageEndpointAuthStatusHandler.{antiForgeryKey, loginOriginKey}
import com.gu.pandomainauth.PageRequest
import com.gu.pandomainauth.oauth.OAuthCallbackPlanner.CallbackPayload
import com.gu.pandomainauth.oauth.OAuthCallbackPlanner.PayloadFailure.{AntiForgeryTokenMismatch, MalformedState, MissingCookie}
import org.apache.http.client.utils.URIBuilder
import org.scalatest.EitherValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.net.{URI, URLEncoder}
import java.nio.charset.StandardCharsets.UTF_8

class CallbackPayloadTest extends AnyFreeSpec with Matchers with EitherValues {

  private def temporaryCookiesFor(state: OAuthState, returnUrl: String): Map[String, String] = Map(
    antiForgeryKey(state.sessionId).name -> URLEncoder.encode(state.antiForgeryToken, UTF_8),
    loginOriginKey(state.sessionId).name -> URLEncoder.encode(returnUrl, UTF_8)
  )

  private def callbackRequest(state: String, cookies: Map[String, String]): PageRequest = PageRequest(
    new URIBuilder("https://example.com/oauthCallback").addParameter("code", "the-code").addParameter("state", state).build(),
    cookies
  )

  private val tabA = OAuthState("tabA", "tokenA")
  private val tabB = OAuthState("tabB", "tokenB")

  "CallbackPayload" - {
    "should use the cookies of the login attempt identified by the `state` parameter" in {
      val payload = CallbackPayload.from(callbackRequest(tabA.value, temporaryCookiesFor(tabA, "/content/a"))).value

      payload shouldBe CallbackPayload("the-code", URI.create("/content/a"), "tabA")
    }

    "should allow concurrent login attempts in different tabs, each returning to its own page" in {
      val cookiesFromBothTabs = temporaryCookiesFor(tabA, "/content/a") ++ temporaryCookiesFor(tabB, "/content/b")

      CallbackPayload.from(callbackRequest(tabA.value, cookiesFromBothTabs)).value.returnUrl shouldBe URI.create("/content/a")
      CallbackPayload.from(callbackRequest(tabB.value, cookiesFromBothTabs)).value.returnUrl shouldBe URI.create("/content/b")
    }

    "should reject a callback whose anti-forgery token doesn't match the cookie for its session" in {
      val forgedState = OAuthState("tabA", "attackersToken")

      CallbackPayload.from(callbackRequest(forgedState.value, temporaryCookiesFor(tabA, "/content/a"))).left.value shouldBe AntiForgeryTokenMismatch
    }

    "should reject a callback for a session that this browser has no cookies for" in {
      CallbackPayload.from(callbackRequest(tabB.value, temporaryCookiesFor(tabA, "/content/a"))).left.value shouldBe
        MissingCookie(antiForgeryKey("tabB").name)
    }

    "should reject a callback whose `state` parameter lacks a session ID" in {
      CallbackPayload.from(callbackRequest("tokenA", temporaryCookiesFor(tabA, "/content/a"))).left.value shouldBe MalformedState
    }
  }
}
