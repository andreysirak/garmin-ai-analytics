package com.garmin.analytics.chat.execution;

import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Deadline, cancellation and model-call accounting for one request. */
public final class ChatExecutionContext {

  private final long expiresAtNanos;
  private volatile boolean cancelled;
  private final AtomicInteger modelCalls = new AtomicInteger();

  ChatExecutionContext(long expiresAtNanos) {
    this.expiresAtNanos = expiresAtNanos;
  }

  public int startModelCall() {
    check();
    return modelCalls.incrementAndGet();
  }

  public void check() {
    if (remainingNanos() <= 0) {
      throw new ChatRequestTimeoutException(null);
    }
    if (cancelled || Thread.currentThread().isInterrupted()) {
      throw new ChatRequestInterruptedException(null);
    }
  }

  long remainingNanos() {
    return expiresAtNanos - System.nanoTime();
  }

  void cancel() {
    cancelled = true;
  }

  int modelCalls() {
    return modelCalls.get();
  }
}
