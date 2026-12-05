package com.garmin.analytics.chat.service.impl;

import static com.garmin.analytics.chat.support.ChatTestSupport.PROPERTIES;
import static com.garmin.analytics.chat.support.ChatTestSupport.WEEK;
import static com.garmin.analytics.chat.support.ChatTestSupport.clarify;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.result;
import static com.garmin.analytics.chat.support.ChatTestSupport.routed;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.support.ChatTestSupport.AggregationLoader;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.slf4j.MDC;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

class GarminChatServiceExecutionTest {

  private static final AggregationLoader NO_READINGS = query -> {
    throw new AssertionError("Routing must finish before loading readings");
  };

  @Test
  void interruptingTheCallerCancelsTheJdkExchangeAndPreservesInterruptStatus() throws Exception {
    var exchange = new CompletableFuture<HttpResponse<InputStream>>();
    var started = new CountDownLatch(1);
    var cancelled = new CountDownLatch(1);
    exchange.whenComplete((response, error) -> cancelled.countDown());
    var http = mock(HttpClient.class);
    when(http.sendAsync(any(), ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
        .thenAnswer(invocation -> {
          started.countDown();
          return exchange;
        });
    var factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(Duration.ofSeconds(20));
    var client = RestClient.builder().requestFactory(factory).build();
    var chat = service(NO_READINGS, prompt ->
        response(client.get().uri("http://synthetic.invalid").retrieve().body(String.class)));
    var caller = new FutureTask<Void>(() -> {
      assertThatThrownBy(() -> chat.answer("Question"))
          .isInstanceOf(ChatRequestInterruptedException.class)
          .hasCauseInstanceOf(InterruptedException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
      return null;
    });
    var thread = Thread.startVirtualThread(caller);
    try {
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      thread.interrupt();
    }

    caller.get(5, TimeUnit.SECONDS);
    assertThat(cancelled.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(exchange.isCancelled()).isTrue();
  }

  @Test
  void cancellationRemainsVisibleAfterJdbcConsumesTheInterrupt() throws Exception {
    var worker = new CompletableFuture<Thread>();
    var interrupted = new CountDownLatch(1);
    var explanationCalls = new AtomicInteger();
    var chat = service((AggregationLoader) query -> {
      worker.complete(Thread.currentThread());
      try {
        new CountDownLatch(1).await(5, TimeUnit.SECONDS);
      } catch (InterruptedException consumed) {
        interrupted.countDown();
      }
      return List.of(result(query, "123"));
    }, routed(WEEK, prompt -> {
      explanationCalls.incrementAndGet();
      return response("Late explanation");
    }));

    var caller = new FutureTask<>(() -> chat.answer("Question"));
    var callerThread = Thread.startVirtualThread(caller);
    Thread workerThread;
    try {
      workerThread = worker.get(5, TimeUnit.SECONDS);
    } finally {
      callerThread.interrupt();
    }

    assertThatThrownBy(() -> caller.get(5, TimeUnit.SECONDS))
        .hasCauseInstanceOf(ChatRequestInterruptedException.class);
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(workerThread.join(Duration.ofSeconds(5))).isTrue();
    assertThat(explanationCalls.get()).isZero();
  }

  @Test
  void timeoutReturnsWhileTheInterruptedVirtualWorkerIsStillBlocked() throws Exception {
    var worker = new CompletableFuture<Thread>();
    var interrupted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var chat = service(NO_READINGS, prompt -> {
      worker.complete(Thread.currentThread());
      while (true) {
        try {
          release.await();
          break;
        } catch (InterruptedException ignored) {
          interrupted.countDown();
        }
      }
      return response(clarify("METRIC", "Which metric?"));
    }, () -> ChatModelAvailability.Status.AVAILABLE, PROPERTIES, Duration.ofSeconds(2));

    var caller = new FutureTask<>(() -> chat.answer("Question"));
    Thread.startVirtualThread(caller);
    try {
      var workerThread = worker.get(5, TimeUnit.SECONDS);
      assertThat(workerThread.isVirtual()).isTrue();
      assertThatThrownBy(() -> caller.get(5, TimeUnit.SECONDS))
          .hasCauseInstanceOf(ChatRequestTimeoutException.class);
      assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(workerThread.isAlive()).isTrue();
    } finally {
      release.countDown();
    }
    assertThat(worker.get(5, TimeUnit.SECONDS).join(Duration.ofSeconds(5))).isTrue();
  }

  @Test
  void preservesWorkerFailureIdentityAndRestoresCallerMdc() throws Exception {
    var runtime = new IllegalStateException("Synthetic worker failure");
    var error = new AssertionError("Synthetic worker error");
    var workerId = new AtomicReference<String>();
    var chat = service(NO_READINGS, prompt -> {
      workerId.set(MDC.get("chatRequestId"));
      if (prompt.getUserMessage().getText().equals("Runtime failure")) {
        throw runtime;
      }
      throw error;
    });

    try (var correlation = MDC.putCloseable("chatRequestId", "outer")) {
      assertThatThrownBy(() -> chat.answer("Runtime failure")).isSameAs(runtime);
      assertThat(MDC.get("chatRequestId")).isEqualTo("outer");
      assertThat(workerId.get()).isNotBlank().isNotEqualTo("outer");

      assertThatThrownBy(() -> chat.answer("Error")).isSameAs(error);
      assertThat(MDC.get("chatRequestId")).isEqualTo("outer");
    }
  }
}
