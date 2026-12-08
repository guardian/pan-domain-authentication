package com.gu.pandomainauth

import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

class PlayImplOfOAuthHttpClientTest extends AnyFreeSpec with Matchers {
  import PlayImplOfOAuthHttpClient.errorMessageFor

  "errorMessageFor" - {
    "should report the message from an error document nested under the `error` field" in {
      val body = """{"error": {"errors": [{"domain": "global", "reason": "authError", "message": "Invalid Credentials"}], "code": 401, "message": "Invalid Credentials"}}"""

      errorMessageFor(401, body) shouldBe "Error when calling OAuth provider: Invalid Credentials"
    }

    "should not mistake an error document at the top level for a nested one" in {
      val body = """{"errors": [], "code": 401, "message": "Invalid Credentials"}"""

      errorMessageFor(401, body) should startWith("Unknown error when calling OAuth provider [status=401")
    }

    "should report the status and body if the error isn't in the expected form" in {
      errorMessageFor(400, """{"error": "invalid_grant"}""") shouldBe
        """Unknown error when calling OAuth provider [status=400, body={"error": "invalid_grant"}]"""
      errorMessageFor(502, "Bad Gateway") shouldBe "Unknown error when calling OAuth provider [status=502, body=Bad Gateway]"
    }
  }
}
