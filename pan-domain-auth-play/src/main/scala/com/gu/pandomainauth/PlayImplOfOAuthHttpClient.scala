package com.gu.pandomainauth

import cats.*
import cats.syntax.all.*
import com.gu.pandomainauth.model.AuthenticatedUser
import com.gu.pandomainauth.oauth.OAuthCodeToUser.TokenRequestParamsGenerator
import com.gu.pandomainauth.oauth.{Error, JsonWebToken, OAuthCodeToUser, OAuthException, OAuthHttpClient, Token}
import play.api.libs.json.JsValue
import play.api.libs.ws.*
import upickle.default.*

import java.net.URI
import java.time.Instant
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

class PlayImplOfOAuthHttpClient(ws: WSClient)(implicit ec: ExecutionContext) extends OAuthHttpClient[Future] {
  
  override def httpPost(uri: URI, bodyParams: Map[String, String]): Future[String] = 
    ws.url(uri.toString).post(bodyParams.view.mapValues(Seq(_)).toMap).map(oAuthResponse)
  
  override def httpGet(uri: URI, httpHeaders: Map[String, String]): Future[String] =
    ws.url(uri.toString).withHttpHeaders(httpHeaders.toSeq: _*).get().map(oAuthResponse)

  private def oAuthResponse(r: WSResponse): String =
    if (r.status >= 400) throw new OAuthException(PlayImplOfOAuthHttpClient.errorMessageFor(r.status, r.body))
    else r.body 
}

object PlayImplOfOAuthHttpClient {
  /**
   * Google may return an error document, with the details nested under an `error` field, eg
   * `{"error": {"code": 401, "message": "...", "errors": [...]}}`
   */
  def errorMessageFor(status: Int, body: String): String =
    Try(read[Error](ujson.read(body)("error"))).fold(
      _ => s"Unknown error when calling OAuth provider [status=$status, body=$body]",
      error => s"Error when calling OAuth provider: ${error.message}"
    )
}

