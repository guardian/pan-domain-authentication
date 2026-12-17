package com.gu.pandomainauth.oauth

import cats.Id
import org.scalatest.concurrent.Eventually
import org.scalatest.freespec.AnyFreeSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.SpanSugar.*

import java.io.IOException
import java.net.URI
import java.util.concurrent.{CountDownLatch, FutureTask}
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable

class DiscoveryDocumentTest extends AnyFreeSpec with Matchers with Eventually {

  private val discoveryDocumentUri = URI.create("https://example.com/discovery")

  private val fetchedDocument = DiscoveryDocument(
    authorizationEndpoint = URI.create("https://example.com/auth"),
    tokenEndpoint = URI.create("https://example.com/token"),
    userinfoEndpoint = URI.create("https://example.com/userinfo")
  )

  private val fetchedDocumentJson =
    """{"authorization_endpoint":"https://example.com/auth","token_endpoint":"https://example.com/token","userinfo_endpoint":"https://example.com/userinfo"}"""

  /** Each GET request gets the next of the given responses - `None` meaning the request fails. */
  private class StubHttpClient(responses: Option[String]*) extends OAuthHttpClient[Id] {
    private val remainingResponses = mutable.Queue(responses*)
    val requestedUris: mutable.Buffer[URI] = mutable.Buffer.empty

    override def httpPost(uri: URI, bodyParams: Map[String, String]): String = fail("unexpected POST")

    override def httpGet(uri: URI, httpHeaders: Map[String, String]): String = {
      requestedUris += uri
      remainingResponses.dequeue().getOrElse(throw new IOException("fetch failed"))
    }
  }

  "DiscoveryDocument.blockingCache" - {
    "should not fetch the Discovery Document until it's needed, and then only fetch it once" in {
      val httpClient = new StubHttpClient(Some(fetchedDocumentJson))
      val discoveryDocument = DiscoveryDocument.blockingCache(httpClient, discoveryDocumentUri)
      httpClient.requestedUris shouldBe empty

      discoveryDocument() shouldBe fetchedDocument
      discoveryDocument() shouldBe fetchedDocument
      httpClient.requestedUris shouldBe Seq(discoveryDocumentUri)
    }

    "should share the first successful fetch between concurrent callers" in {
      val fetchStarted = new CountDownLatch(1)
      val finishFetch = new CountDownLatch(1)
      val fetchCount = new AtomicInteger()
      val httpClient = new OAuthHttpClient[Id] {
        override def httpPost(uri: URI, bodyParams: Map[String, String]): String = fail("unexpected POST")

        override def httpGet(uri: URI, httpHeaders: Map[String, String]): String = {
          fetchCount.incrementAndGet()
          fetchStarted.countDown()
          if (!finishFetch.await(15, SECONDS)) fail("timed out waiting to finish the fetch")
          fetchedDocumentJson
        }
      }
      val discoveryDocument = DiscoveryDocument.blockingCache(httpClient, discoveryDocumentUri)
      val first = new FutureTask[DiscoveryDocument](() => discoveryDocument())
      val second = new FutureTask[DiscoveryDocument](() => discoveryDocument())
      val firstThread = new Thread(first)
      val secondThread = new Thread(second)
      firstThread.start()
      try {
        fetchStarted.await(5, SECONDS) shouldBe true
        secondThread.start()
        eventually(timeout(5.seconds)) {
          secondThread.getState shouldBe Thread.State.BLOCKED
        }
      } finally {
        finishFetch.countDown()
      }

      first.get(5, SECONDS) shouldBe fetchedDocument
      second.get(5, SECONDS) shouldBe fetchedDocument
      fetchCount.get() shouldBe 1
    }

    "should use Google's defaults if the fetch fails, and retry the fetch the next time it's needed" in {
      val httpClient = new StubHttpClient(None, Some(fetchedDocumentJson))
      val discoveryDocument = DiscoveryDocument.blockingCache(httpClient, discoveryDocumentUri)

      discoveryDocument() shouldBe DiscoveryDocument.GoogleDefaults
      discoveryDocument() shouldBe fetchedDocument
      discoveryDocument() shouldBe fetchedDocument
      httpClient.requestedUris should have size 2
    }
  }
}
