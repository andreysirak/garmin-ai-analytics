package com.garmin.analytics.chat.ai.explanation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ExplanationOutcome;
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
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EvaluatorOptimizerTest {

  private static final String QUESTION = "Question";
  private static final Duration TIMEOUT = Duration.ofSeconds(5);

  private final LocalDate today = LocalDate.parse("2026-11-16");
  private final QueryEvidence evidence =
      new QueryEvidence(Aggregation.SUM, new DateRange(today, today), List.of());
  private final Candidate candidate = new Candidate("Candidate", false, false);
  private final ExplanationEvaluator explanationEvaluator = mock(ExplanationEvaluator.class);
  private final EvidenceExplainer evidenceExplainer = mock(EvidenceExplainer.class);
  private final EvaluatorOptimizer evaluatorOptimizer =
      new EvaluatorOptimizer(explanationEvaluator, evidenceExplainer);

  @Test
  void reportsInitialBudgetRejectionWithoutEvaluationOrRevision() {
    when(evidenceExplainer.generateInitial(eq(QUESTION), eq(evidence), any()))
        .thenReturn(Optional.empty());

    assertThat(explain(TIMEOUT)).isEqualTo(new ExplanationOutcome.InitialContextLimit());

    verifyOnlyInitialGeneration();
    verifyNoInteractions(explanationEvaluator);
  }

  @Test
  void requestsFallbackWhenTheOnlyRevisionExceedsTheBudget() {
    var feedback = "Use the verified values.";
    when(evidenceExplainer.generateInitial(eq(QUESTION), eq(evidence), any()))
        .thenReturn(Optional.of(candidate));
    when(explanationEvaluator.evaluate(candidate, evidence, today))
        .thenReturn(new Assessment(Evaluation.NEEDS_IMPROVEMENT, feedback));
    when(evidenceExplainer.revise(eq(QUESTION), eq(evidence), eq(feedback), any()))
        .thenReturn(Optional.empty());

    assertThat(explain(TIMEOUT)).isEqualTo(new ExplanationOutcome.FallbackRequired());

    var order = inOrder(evidenceExplainer, explanationEvaluator);
    order.verify(evidenceExplainer).generateInitial(eq(QUESTION), eq(evidence), any());
    order.verify(explanationEvaluator).evaluate(candidate, evidence, today);
    order.verify(evidenceExplainer).revise(eq(QUESTION), eq(evidence), eq(feedback), any());
    verifyNoMoreInteractions(evidenceExplainer, explanationEvaluator);
  }

  @Test
  void cancelsEvaluationWhenTheSharedDeadlineExpires() throws Exception {
    var interrupted = new CountDownLatch(1);
    when(evidenceExplainer.generateInitial(eq(QUESTION), eq(evidence), any()))
        .thenReturn(Optional.of(candidate));
    when(explanationEvaluator.evaluate(candidate, evidence, today)).thenAnswer(call -> {
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException expected) {
        interrupted.countDown();
        Thread.currentThread().interrupt();
      }
      return new Assessment(Evaluation.PASS, "");
    });

    assertThatThrownBy(() -> explain(Duration.ofSeconds(2)))
        .isInstanceOf(ChatRequestTimeoutException.class);
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    verifyOnlyInitialGeneration();
  }

  @Test
  void propagatesAnUnexpectedEvaluatorFailureWithoutRevising() {
    var failure = new IllegalStateException("Unexpected evaluation failure");
    when(evidenceExplainer.generateInitial(eq(QUESTION), eq(evidence), any()))
        .thenReturn(Optional.of(candidate));
    when(explanationEvaluator.evaluate(candidate, evidence, today)).thenThrow(failure);

    assertThatThrownBy(() -> explain(TIMEOUT)).isSameAs(failure);
    verifyOnlyInitialGeneration();
  }

  private void verifyOnlyInitialGeneration() {
    verify(evidenceExplainer).generateInitial(eq(QUESTION), eq(evidence), any());
    verifyNoMoreInteractions(evidenceExplainer);
  }

  private ExplanationOutcome explain(Duration timeout) {
    return new ChatRequestExecutor(new ChatExecutionProperties(timeout)).execute(context ->
        evaluatorOptimizer.explain(QUESTION, evidence, today, context));
  }
}
