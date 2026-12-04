package com.gu.pandomainauth.internal

import org.scalatest.concurrent.ScalaFutures
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{ExecutionContext, Future, Promise}

class RetryingFutureCacheTest extends AnyFlatSpec with Matchers with ScalaFutures {

  // Runs each load synchronously, so a load that fails has already failed by the time the constructor
  // returns. Otherwise these tests would race the initial load.
  private implicit val ec: ExecutionContext = ExecutionContext.parasitic

  "RetryingFutureCache" should "start loading immediately, and not reload after a successful load" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache(() => Future.successful(loads.incrementAndGet()))
    loads.get() shouldBe 1

    cache.get().futureValue shouldBe 1
    cache.get().futureValue shouldBe 1
    loads.get() shouldBe 1
  }

  it should "retry the load on the next get() after a failure" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else Future.successful("loaded")
    )
    loads.get() shouldBe 1

    cache.get().futureValue shouldBe "loaded"
    cache.get().futureValue shouldBe "loaded"
    loads.get() shouldBe 2
  }

  it should "expose the failure to callers who got the load while it was in flight, then retry on the next get()" in {
    val loads = new AtomicInteger()
    val firstResult = Promise[String]()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) firstResult.future else Future.successful("loaded")
    )

    val inFlight = cache.get()
    firstResult.failure(new RuntimeException("boom"))

    inFlight.failed.futureValue.getMessage shouldBe "boom"
    loads.get() shouldBe 1
    cache.get().futureValue shouldBe "loaded"
    loads.get() shouldBe 2
  }

  it should "share a single in-flight retry between concurrent callers" in {
    val loads = new AtomicInteger()
    val retryResult = Promise[String]()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else retryResult.future
    )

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

    cache.get().futureValue shouldBe "loaded"
    loads.get() shouldBe 2
  }

  it should "capture a synchronously-thrown exception as the failure of the load" in {
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache[String](() => throw new RuntimeException(s"sync boom ${loads.incrementAndGet()}"))

    cache.get().failed.futureValue.getMessage shouldBe "sync boom 2"
  }

  it should "expose a failed load to callers of get() until the retry completes" in {
    val retryResult = Promise[String]()
    val loads = new AtomicInteger()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else retryResult.future
    )

    val retry = cache.get()
    retryResult.failure(new RuntimeException("boom again"))
    retry.failed.futureValue.getMessage shouldBe "boom again"
  }

  "latestSuccess" should "return None while loading, without blocking, and the value once loaded" in {
    val result = Promise[String]()
    val cache = new RetryingFutureCache(() => result.future)

    cache.latestSuccess() shouldBe None
    result.success("loaded")
    cache.latestSuccess() shouldBe Some("loaded")
  }

  it should "return None after a failure, and start a retry in the background" in {
    val loads = new AtomicInteger()
    val retryResult = Promise[String]()
    val cache = new RetryingFutureCache(() =>
      if (loads.incrementAndGet() == 1) Future.failed(new RuntimeException("boom")) else retryResult.future
    )

    cache.latestSuccess() shouldBe None
    loads.get() shouldBe 2

    retryResult.success("loaded")
    cache.latestSuccess() shouldBe Some("loaded")
    loads.get() shouldBe 2
  }
}
