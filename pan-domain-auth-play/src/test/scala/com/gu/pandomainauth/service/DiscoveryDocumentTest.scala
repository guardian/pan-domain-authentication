package com.gu.pandomainauth.service

import cats.Id
import com.gu.pandomainauth.oauth.{DiscoveryDocument, OAuthHttpClient}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import upickle.default.*

class DiscoveryDocumentTest extends AnyFlatSpec with Matchers {

  val typicalDiscoveryDocument: DiscoveryDocument = com.gu.pandomainauth.oauth.DiscoveryDocument(
    authorizationEndpoint = URI.create("https://accounts.google.com/o/oauth2/v2/auth"),
    tokenEndpoint = URI.create("https://oauth2.googleapis.com/token"),
    userinfoEndpoint = URI.create("https://openidconnect.googleapis.com/v1/userinfo")
  )

  val openidConf: String = new String(getClass.getResourceAsStream(s"/openid-configuration.sample.json").readAllBytes(), UTF_8)

  "Parser for Discovery Document" should "get the 3 fields we care about" in {
    read[DiscoveryDocument](openidConf) shouldEqual typicalDiscoveryDocument
  }

  "DiscoveryDocument.GoogleDefaults" should "match the endpoints in Google's actual Discovery Document" in {
    DiscoveryDocument.GoogleDefaults shouldEqual read[DiscoveryDocument](openidConf)
  }

  "DiscoveryDocument.fetch" should "GET the Discovery Document using the supplied OAuthHttpClient" in {
    val discoveryDocumentUri = URI.create("https://accounts.google.com/.well-known/openid-configuration")
    var requestedUris = Seq.empty[URI]

    val httpClient = new OAuthHttpClient[Id] {
      override def httpPost(uri: URI, bodyParams: Map[String, String]): Id[String] = fail("Should not POST")
      override def httpGet(uri: URI, httpHeaders: Map[String, String]): Id[String] = {
        requestedUris :+= uri
        openidConf
      }
    }

    DiscoveryDocument.fetch(httpClient, discoveryDocumentUri) shouldEqual typicalDiscoveryDocument
    requestedUris shouldEqual Seq(discoveryDocumentUri)
  }
}
