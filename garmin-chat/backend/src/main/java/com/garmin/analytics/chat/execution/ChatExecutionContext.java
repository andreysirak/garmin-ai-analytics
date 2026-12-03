package com.garmin.analytics.chat.execution;

import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Deadline, cancellation and model-call accounting for one request. */
public final class ChatExecutionContext {

  private final long expiresAtNanos;
  private volatile boolean cancelled;
  private final AtomicInteger modelCalls = new AtomicInteger();

  public ChatExecutionContext(long expiresAtNanos) {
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

  public long remainingNanos() {
    return expiresAtNanos - System.nanoTime();
  }

  public void cancel() {
    cancelled = true;
  }

  public int modelCalls() {
    return modelCalls.get();
  }
}
