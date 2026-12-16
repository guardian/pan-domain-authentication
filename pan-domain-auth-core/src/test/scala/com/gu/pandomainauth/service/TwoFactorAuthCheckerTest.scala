package com.gu.pandomainauth.service

import cats.Id
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger

class TwoFactorAuthCheckerTest extends AnyFreeSpec with Matchers {

  "deferredUntilFirstUse" - {
    "should not create the checker until a check is made, and then only create it once" in {
      val creations = new AtomicInteger()
      val checker = TwoFactorAuthChecker.deferredUntilFirstUse[Id] {
        creations.incrementAndGet()
        (userEmail: String) => userEmail.startsWith("2fa")
      }
      creations.get() shouldBe 0

      checker.check("2fa.user@example.com") shouldBe true
      checker.check("other.user@example.com") shouldBe false
      creations.get() shouldBe 1
    }

    "should surface a failure to create the checker when a check is made, not before" in {
      val checker = TwoFactorAuthChecker.deferredUntilFirstUse[Id](throw new IllegalStateException("can't load key"))

      the[IllegalStateException] thrownBy checker.check("user@example.com") should have message "can't load key"
    }
  }
}
