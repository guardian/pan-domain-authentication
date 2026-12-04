package com.gu.pandomainauth.internal

import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.{ExecutionContext, Future, Promise}

/**
 * Holds the result of an asynchronous load, starting the load immediately. If the load fails, the next
 * call to `get()` starts a new attempt. Only the caller that wins the `compareAndSet` triggers the reload,
 * so concurrent callers share a single in-flight attempt rather than each starting their own.
 */
private[pandomainauth] class RetryingFutureCache[T](load: () => Future[T])(implicit ec: ExecutionContext) {
  private def start(): Future[T] = Future.delegate(load())

  private val holder: AtomicReference[Future[T]] = new AtomicReference(start())

  def get(): Future[T] = {
    val current = holder.get()
    if (!current.value.exists(_.isFailure)) current else {
      val retry = Promise[T]()
      if (holder.compareAndSet(current, retry.future)) {
        retry.completeWith(start())
        retry.future
      } else holder.get()
    }
  }

  /**
   * The successfully-loaded value, if there is one yet. Never blocks - but if the last load failed,
   * this starts a retry in the background.
   */
  def latestSuccess(): Option[T] = get().value.flatMap(_.toOption)
}
