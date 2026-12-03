package com.garmin.analytics.chat.ai.explanation;

import static com.garmin.analytics.chat.support.ChatTestSupport.PROPERTIES;
import static com.garmin.analytics.chat.support.ChatTestSupport.WEEK;
import static com.garmin.analytics.chat.support.ChatTestSupport.model;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.result;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Failure;
import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.support.ChatTestSupport.AggregationLoader;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EvaluatorOptimizerTest {

  private final LocalDate today = LocalDate.parse("2026-11-16");
  private final Candidate candidate = new Candidate("Candidate", false, false);
  private final ExplanationEvaluator explanationEvaluator = mock(ExplanationEvaluator.class);
  private final AtomicInteger explanationCalls = new AtomicInteger();

  @Test
  void cancelsEvaluationWhenTheSharedDeadlineExpires() throws Exception {
    var interrupted = new CountDownLatch(1);
    when(explanationEvaluator.evaluate(eq(candidate), any(), eq(today))).thenAnswer(call -> {
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException expected) {
        interrupted.countDown();
        Thread.currentThread().interrupt();
      }
      return new Assessment(Evaluation.PASS, Failure.NONE);
    });

    assertThatThrownBy(() -> evaluate(Duration.ofSeconds(2)))
        .isInstanceOf(ChatRequestTimeoutException.class);
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(explanationCalls.get()).isEqualTo(1);
  }

  @Test
  void propagatesAnUnexpectedEvaluatorFailureWithoutRevising() {
    var failure = new IllegalStateException("Unexpected evaluation failure");
    when(explanationEvaluator.evaluate(eq(candidate), any(), eq(today))).thenThrow(failure);

    assertThatThrownBy(() -> evaluate(Duration.ofSeconds(5))).isSameAs(failure);
    assertThat(explanationCalls.get()).isEqualTo(1);
  }

  private void evaluate(Duration timeout) throws IOException {
    var chat = service((AggregationLoader) query -> List.of(result(query, "123")),
        model(WEEK, prompt -> {
          explanationCalls.incrementAndGet();
          return response(candidate.text());
        }), () -> ChatModelAvailability.Status.AVAILABLE, PROPERTIES, timeout, explanationEvaluator);
    chat.answer("Question");
  }
}
