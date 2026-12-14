package com.gu.pandomainauth.action

import com.gu.pandomainauth.model.{AuthenticatedUser, User}
import com.gu.pandomainauth.service.CookieUtils
import com.gu.pandomainauth.{PanDomainAuthSettingsRefresher, S3BucketLoader}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.typedmap.TypedMap
import play.api.libs.ws.WSClient
import play.api.mvc.*
import play.api.mvc.request.{Cell, RemoteConnection, RequestAttrKey, RequestFactory, RequestTarget}

import java.io.{ByteArrayInputStream, FileNotFoundException, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.time.Instant
import java.time.temporal.ChronoUnit.HOURS
import java.util.Base64
import java.util.concurrent.Executors.newScheduledThreadPool
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}

/**
 * The 2FA checker loads a service-account key from S3, and should only be created when a user logs in - so
 * a problem loading that key mustn't break requests from users who are already logged in.
 */
class AuthActionTwoFactorSettingsTest extends AnyFreeSpec with Matchers with BeforeAndAfterAll {

  private val scheduler = newScheduledThreadPool(1)

  override def afterAll(): Unit = scheduler.shutdown()

  private val settingsFileKey = "example.com.settings"

  private val settingsFile: String = {
    val keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
    def base64(bytes: Array[Byte]) = Base64.getEncoder.encodeToString(bytes)
    s"""publicKey=${base64(keyPair.getPublic.getEncoded)}
       |privateKey=${base64(keyPair.getPrivate.getEncoded)}
       |cookieName=auth-cookie-name
       |clientId=client-id
       |clientSecret=client-secret
       |discoveryDocumentUrl=https://example.com/discovery
       |google2faUser=admin@example.com
       |multifactorGroupId=2fa@example.com
       |googleServiceAccountId=service-account@example.com
       |googleServiceAccountCert=missing-service-account-cert.p12
       |""".stripMargin
  }

  private val authActions = new AuthActions {
    override val wsClient: WSClient = null
    override val controllerComponents: ControllerComponents =
      DefaultControllerComponents(null, null, null, null, null, ExecutionContext.parasitic)
    override val panDomainSettings: PanDomainAuthSettingsRefresher = new PanDomainAuthSettingsRefresher(
      domain = "example.com",
      system = "test-system",
      s3BucketLoader = new S3BucketLoader {
        override def inputStreamFetching(key: String): InputStream =
          if (key == settingsFileKey) new ByteArrayInputStream(settingsFile.getBytes(UTF_8))
          else throw new FileNotFoundException(s"No such key: $key")
      },
      settingsFileKey = settingsFileKey,
      scheduler = scheduler
    )
    override val authCallbackUrl: String = "https://example.com/oauthCallback"

    override def validateUser(authedUser: AuthenticatedUser): Boolean = true
  }

  private def requestWithCookies(cookies: (String, String)*): RequestHeader = RequestFactory.plain.createRequestHeader(
    RemoteConnection("127.0.0.1", secure = true, clientCertificateChain = None),
    "GET",
    RequestTarget("/page", "/page", Map.empty),
    "HTTP/1.1",
    Headers(),
    TypedMap(RequestAttrKey.Cookies -> Cell(Cookies(cookies.map { case (name, value) => Cookie(name, value) })))
  )

  private def pageResponseFor(request: RequestHeader): Result = Await.result(
    authActions.AuthAction.authenticateRequest(request)(user => Future.successful(Results.Ok(s"Hello ${user.email}"))),
    5.seconds
  )

  "When 2FA checking is configured, but the 2FA checker can't be created, AuthAction should still" - {
    "allow a user who is already logged in" in {
      val authCookie = CookieUtils.generateCookieData(
        AuthenticatedUser(User("Test", "User", "test.user@example.com", None), "test-system", Set("test-system"), Instant.now().plus(1, HOURS), multiFactor = true),
        authActions.panDomainSettings.settings.signingAndVerification
      )

      pageResponseFor(requestWithCookies("auth-cookie-name" -> authCookie)).header.status shouldBe 200
    }

    "send a user who isn't logged in to Google to log in" in {
      val response = pageResponseFor(requestWithCookies())

      response.header.status shouldBe 303
      response.header.headers("Location") should startWith("https://accounts.google.com/")
    }
  }
}
