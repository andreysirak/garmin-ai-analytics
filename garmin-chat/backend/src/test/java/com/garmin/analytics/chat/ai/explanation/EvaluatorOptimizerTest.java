package com.garmin.analytics.chat.ai.explanation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EvaluatorOptimizerTest {

  private final LocalDate today = LocalDate.parse("2026-11-16");
  private final QueryEvidence evidence =
      new QueryEvidence(Aggregation.SUM, new DateRange(today, today), List.of());
  private final Candidate candidate = new Candidate("Candidate", false, false);
  private final ExplanationEvaluator explanationEvaluator = mock(ExplanationEvaluator.class);
  private final EvidenceExplainer evidenceExplainer = mock(EvidenceExplainer.class);
  private final EvaluatorOptimizer evaluatorOptimizer =
      new EvaluatorOptimizer(explanationEvaluator, evidenceExplainer);

  @Test
  void cancelsEvaluationWhenTheSharedDeadlineExpires() throws Exception {
    var interrupted = new CountDownLatch(1);
    when(explanationEvaluator.evaluate(candidate, evidence, today)).thenAnswer(call -> {
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException expected) {
        interrupted.countDown();
        Thread.currentThread().interrupt();
      }
      return new Assessment(Evaluation.PASS, "");
    });

    assertThatThrownBy(() -> evaluate(Duration.ofSeconds(2)))
        .isInstanceOf(ChatRequestTimeoutException.class);
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    verifyNoInteractions(evidenceExplainer);
  }

  @Test
  void propagatesAnUnexpectedEvaluatorFailureWithoutRevising() {
    var failure = new IllegalStateException("Unexpected evaluation failure");
    when(explanationEvaluator.evaluate(candidate, evidence, today)).thenThrow(failure);

    assertThatThrownBy(() -> evaluate(Duration.ofSeconds(5))).isSameAs(failure);
    verifyNoInteractions(evidenceExplainer);
  }

  private EvaluatorOptimizer.ReviewedExplanation evaluate(Duration timeout) {
    return new ChatRequestExecutor(new ChatExecutionProperties(timeout)).execute(context ->
        evaluatorOptimizer.evaluateAndRevise("Question", evidence, today, candidate, context));
  }
}
