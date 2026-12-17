package com.gu.pandomainauth.service

import com.gu.pandomainauth.{PanDomainAuthSettingsRefresher, S3BucketLoader}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, FileNotFoundException, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.Executors.newScheduledThreadPool
import scala.collection.mutable

class Google2FAGroupCheckerTest extends AnyFreeSpec with Matchers with BeforeAndAfterAll {

  private val scheduler = newScheduledThreadPool(1)

  override def afterAll(): Unit = scheduler.shutdown()

  private val settingsFileKey = "example.com.settings"

  private def settingsFile(extraSettings: String): String = {
    val keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
    def base64(bytes: Array[Byte]) = Base64.getEncoder.encodeToString(bytes)
    s"""publicKey=${base64(keyPair.getPublic.getEncoded)}
       |privateKey=${base64(keyPair.getPrivate.getEncoded)}
       |cookieName=auth-cookie-name
       |clientId=client-id
       |clientSecret=client-secret
       |discoveryDocumentUrl=https://example.com/discovery
       |$extraSettings
       |""".stripMargin
  }

  /** Only has the settings file - fetching anything else, like the 2FA service-account key, fails. */
  private class StubS3BucketLoader(settings: String) extends S3BucketLoader {
    val otherKeysRequested: mutable.Buffer[String] = mutable.Buffer.empty

    override def inputStreamFetching(key: String): InputStream =
      if (key == settingsFileKey) new ByteArrayInputStream(settings.getBytes(UTF_8)) else {
        otherKeysRequested += key
        throw new FileNotFoundException(s"No such key: $key")
      }
  }

  private def settingsRefresherUsing(s3BucketLoader: S3BucketLoader) =
    new PanDomainAuthSettingsRefresher("example.com", "test-system", s3BucketLoader, settingsFileKey, scheduler)

  "Google2FAGroupChecker.deferredFor" - {
    "should give no checker when the Panda settings don't configure a Google 2FA group" in {
      val s3BucketLoader = new StubS3BucketLoader(settingsFile(""))

      Google2FAGroupChecker.deferredFor(settingsRefresherUsing(s3BucketLoader), "test-app") shouldBe None
    }

    "should give a checker that only loads the service-account key from S3 when a 2FA check is made" in {
      val s3BucketLoader = new StubS3BucketLoader(settingsFile(
        """google2faUser=admin@example.com
          |multifactorGroupId=2fa@example.com
          |googleServiceAccountId=service-account@cupcat.com
          |googleServiceAccountCert=service-account-cert.p12""".stripMargin
      ))

      val checker = Google2FAGroupChecker.deferredFor(settingsRefresherUsing(s3BucketLoader), "test-app")
      checker shouldBe defined
      s3BucketLoader.otherKeysRequested shouldBe empty

      a[FileNotFoundException] should be thrownBy checker.get.check("user@example.com")
      s3BucketLoader.otherKeysRequested should contain("service-account-cert.p12")
    }
  }
}
