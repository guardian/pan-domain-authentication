package com.gu.pandomainauth.internal

import org.scalatest.concurrent.ScalaFutures
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}

class RetryingFutureCacheTest extends AnyFlatSpec with Matchers with ScalaFutures {

  "RetryingFutureCache" should "start loading immediately, and not reload after a successful load" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache(() => Future.successful(loads.incrementAndGet()))

    cache.get().futureValue shouldBe 1
    cache.get().futureValue shouldBe 1
    loads.get() shouldBe 1
  }

  it should "retry the load on the next get() after a failure" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else Future.successful("loaded")
    )

    cache.get().failed.futureValue.getMessage shouldBe "boom"
    cache.get().futureValue shouldBe "loaded"
    cache.get().futureValue shouldBe "loaded"
    loads.get() shouldBe 2
  }

  it should "share a single in-flight retry between concurrent callers" in {
    val loads = new AtomicInteger()
    val retryResult = Promise[String]()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else retryResult.future
    )
    cache.get().failed.futureValue

    val concurrentGets = (1 to 10).map(_ => cache.get())
    retryResult.success("loaded")

    Future.sequence(concurrentGets).futureValue.toSet shouldBe Set("loaded")
    loads.get() shouldBe 2
  }

  it should "treat a load that throws synchronously as a failed load, rather than throwing" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache[String](() =>
      if (loads.incrementAndGet() == 1) throw new RuntimeException("sync boom") else Future.successful("loaded")
    )

    cache.get().failed.futureValue.getMessage shouldBe "sync boom"
    cache.get().futureValue shouldBe "loaded"
  }

  "latestSuccess" should "return None while loading, without blocking, and the value once loaded" in {
    val result = Promise[String]()
    val cache = new RetryingFutureCache(() => result.future)

    cache.latestSuccess() shouldBe None
    result.success("loaded")
    cache.get().futureValue
    cache.latestSuccess() shouldBe Some("loaded")
  }

  it should "return None after a failure, and start a retry in the background" in {
    val loads = new AtomicInteger()
    val retryResult = Promise[String]()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else retryResult.future
    )
    cache.get().failed.futureValue

    cache.latestSuccess() shouldBe None
    retryResult.success("loaded")
    cache.get().futureValue shouldBe "loaded"
    cache.latestSuccess() shouldBe Some("loaded")
    loads.get() shouldBe 2
  }
}
