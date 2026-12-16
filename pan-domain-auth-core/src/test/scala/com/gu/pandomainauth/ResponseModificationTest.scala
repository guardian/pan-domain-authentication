package com.gu.pandomainauth

import com.gu.pandomainauth.ResponseModification.CookieChanges
import com.gu.pandomainauth.ResponseModification.CookieChanges.{CookieValue, NameAndDomain}
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class ResponseModificationTest extends AnyFreeSpec with Matchers {

  "CookieChanges.setCookieHeaders" - {
    "should set a session cookie on the given domain" in {
      CookieChanges(setCookies = Map(NameAndDomain("auth-cookie", Some("example.com")) -> CookieValue("auth-value")))
        .setCookieHeaders shouldBe Seq("auth-cookie=auth-value; Path=/; Domain=example.com; Secure; HttpOnly")
    }

    "should set a temporary, host-only, cross-site cookie" in {
      SampleCookieChanges.sampleLoginOrigin.setCookieHeaders shouldBe Seq(
        "panda-loginOriginUrl-9dj0rf=%2Fcontent%2F69c467708f0861c75ee0b1ff%2Fversions; Path=/; Max-Age=300; Secure; HttpOnly; SameSite=None"
      )
    }

    "should wipe a cookie by expiring it immediately" in {
      CookieChanges(wipeCookies = Set(NameAndDomain("auth-cookie", Some("example.com"))))
        .setCookieHeaders shouldBe Seq("auth-cookie=; Path=/; Domain=example.com; Max-Age=0; Secure; HttpOnly")
    }
  }

  "ResponseModification.asHttpHeaders" - {
    "should include the response headers, and a Set-Cookie header for each cookie change" in {
      ResponseModification(
        cookies = Some(CookieChanges(
          setCookies = Map(NameAndDomain("new-cookie", None) -> CookieValue("value")),
          wipeCookies = Set(NameAndDomain("old-cookie", None))
        )),
        responseHeaders = Map("X-Panda-Header" -> "header-value")
      ).asHttpHeaders shouldBe Seq(
        "X-Panda-Header" -> "header-value",
        "Set-Cookie" -> "new-cookie=value; Path=/; Secure; HttpOnly",
        "Set-Cookie" -> "old-cookie=; Path=/; Max-Age=0; Secure; HttpOnly"
      )
    }

    "should be empty when there are no modifications" in {
      ResponseModification().asHttpHeaders shouldBe empty
    }
  }
}
