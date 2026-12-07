package com.gu.pandomainauth.oauth

import org.scalatest.OptionValues
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

class OAuthStateTest extends AnyFreeSpec with Matchers with OptionValues {

  "OAuthState" - {
    "should survive a round trip through the OAuth `state` parameter" in {
      val state = OAuthState.generate()

      OAuthState.parse(state.value).value shouldBe state
    }

    "should generate a different session ID and anti-forgery token for each login attempt" in {
      val states = Seq.fill(100)(OAuthState.generate())

      states.map(_.sessionId).distinct.size shouldBe 100
      states.map(_.antiForgeryToken).distinct.size shouldBe 100
    }

    "should not parse a `state` parameter that lacks a session ID or anti-forgery token" in {
      OAuthState.parse("tokenWithoutSessionId") shouldBe None
      OAuthState.parse("+token") shouldBe None
      OAuthState.parse("session+") shouldBe None
      OAuthState.parse("a+b+c") shouldBe None
    }
  }
}
