package com.garmin.analytics.chat.execution;

import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.model.DateRange;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/** Deadline, cancellation and model-call accounting for one request. */
public final class ChatExecutionContext {

  private static final ScopedValue<ChatExecutionContext> CURRENT = ScopedValue.newInstance();

  private final long expiresAtNanos;
  private volatile boolean cancelled;
  private final AtomicInteger modelCalls = new AtomicInteger();

  private boolean readCompleted;
  private DateRange readingsRange;

  public ChatExecutionContext(long expiresAtNanos) {
    this.expiresAtNanos = expiresAtNanos;
  }

  public <T> T run(ScopedValue.CallableOp<T, RuntimeException> operation) {
    return ScopedValue.where(CURRENT, this).call(operation);
  }

  public static ChatExecutionContext current() {
    return CURRENT.isBound() ? CURRENT.get() : null;
  }

  public static <T> List<T> read(Supplier<List<T>> operation, Function<T, LocalDate> date) {
    var context = current();
    if (context == null) {
      return operation.get();
    }

    context.check();
    List<T> rows = operation.get();
    context.check();
    context.recordDates(rows.stream().map(date).filter(Objects::nonNull).toList());
    return rows;
  }

  private void recordDates(List<LocalDate> dates) {
    DateRange range = null;
    if (!dates.isEmpty()) {
      var candidate = new DateRange(dates.getFirst(), dates.getLast());
      if (dates.stream().distinct().count() == candidate.inclusiveDays()) {
        range = candidate;
      }
    }
    // Only advertise a range when the successful reads agree and have no date gaps.
    readingsRange = !readCompleted || Objects.equals(readingsRange, range) ? range : null;
    readCompleted = true;
  }

  public DateRange readingsRange() {
    return readingsRange;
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
