package com.gu.pandomainauth.action

import com.gu.pandomainauth.model.AuthenticatedUser
import com.gu.pandomainauth.{PanDomainAuthSettingsRefresher, S3BucketLoader}
import com.gu.pandomainauth.webframeworks.WebFrameworkAdapter.ApiResponseAdapter
import org.scalatest.BeforeAndAfterAll
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import play.api.http.HttpEntity
import play.api.libs.typedmap.TypedMap
import play.api.libs.ws.WSClient
import play.api.mvc.*
import play.api.mvc.request.{Cell, RemoteConnection, RequestAttrKey, RequestFactory, RequestTarget}

import java.io.{ByteArrayInputStream, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.Executors.newScheduledThreadPool
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}

class ApiAuthActionTest extends AnyFreeSpec with Matchers with BeforeAndAfterAll {

  private val scheduler = newScheduledThreadPool(1)

  override def afterAll(): Unit = scheduler.shutdown()

  private val settingsFile: String = {
    val keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
    def base64(bytes: Array[Byte]) = Base64.getEncoder.encodeToString(bytes)
    s"""publicKey=${base64(keyPair.getPublic.getEncoded)}
       |privateKey=${base64(keyPair.getPrivate.getEncoded)}
       |cookieName=auth-cookie-name
       |clientId=client-id
       |clientSecret=client-secret
       |discoveryDocumentUrl=https://example.com/discovery
       |""".stripMargin
  }

  class TestAuthActions extends AuthActions {
    override val wsClient: WSClient = null
    override val controllerComponents: ControllerComponents =
      DefaultControllerComponents(null, null, null, null, null, ExecutionContext.parasitic)
    override val panDomainSettings: PanDomainAuthSettingsRefresher = new PanDomainAuthSettingsRefresher(
      domain = "example.com",
      system = "composer",
      s3BucketLoader = new S3BucketLoader {
        override def inputStreamFetching(key: String): InputStream = new ByteArrayInputStream(settingsFile.getBytes(UTF_8))
      },
      settingsFileKey = "example.com.settings",
      scheduler = scheduler
    )
    override val authCallbackUrl: String = "https://example.com/oauthCallback"

    override def validateUser(authedUser: AuthenticatedUser): Boolean = true

    object VerboseAPIAuthAction extends AbstractApiAuthAction {
      override def apiResponses: ApiResponseAdapter[Result] = statusCode => statusCode.code match {
        case 401 => Results.Unauthorized("Not authenticated")
        case other => Results.Status(other)(s"Denied: ${statusCode.message}")
      }
    }
  }

  private val authActions = new TestAuthActions

  private def requestWithCookies(cookies: (String, String)*): RequestHeader = RequestFactory.plain.createRequestHeader(
    RemoteConnection("127.0.0.1", secure = true, clientCertificateChain = None),
    "GET",
    RequestTarget("/api/content", "/api/content", Map.empty),
    "HTTP/1.1",
    Headers(),
    TypedMap(RequestAttrKey.Cookies -> Cell(Cookies(cookies.map { case (name, value) => Cookie(name, value) })))
  )

  private def responseOf(action: authActions.AbstractApiAuthAction, request: RequestHeader): Result =
    Await.result(action.authenticateRequest(request)(_ => fail("access should not have been allowed")), 5.seconds)

  private def bodyOf(result: Result): String = result.body match {
    case HttpEntity.Strict(data, _) => data.utf8String
    case other => fail(s"unexpected body $other")
  }

  "API auth actions" - {
    "should, by default, respond with a bare 401 if there is no auth cookie" in {
      val response = responseOf(authActions.APIAuthAction, requestWithCookies())

      response.header.status shouldBe 401
      bodyOf(response) shouldBe empty
    }

    "should use the app's customised response if there is no auth cookie" in {
      val response = responseOf(authActions.VerboseAPIAuthAction, requestWithCookies())

      response.header.status shouldBe 401
      bodyOf(response) shouldBe "Not authenticated"
    }

    "should use the app's customised response, and still wipe the auth cookie, if the auth cookie is invalid" in {
      val response = responseOf(authActions.VerboseAPIAuthAction, requestWithCookies("auth-cookie-name" -> "not-a-valid-panda-cookie"))

      response.header.status shouldBe 401
      bodyOf(response) shouldBe "Not authenticated"
      response.newCookies shouldBe Seq(DiscardingCookie("auth-cookie-name", domain = Some("example.com"), secure = true).toCookie)
    }
  }
}
