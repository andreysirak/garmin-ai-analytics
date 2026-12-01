package com.garmin.analytics.chat.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ExplanationOutcome;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatCompletionOutcomeTest {

  private final ChatCompletion completion = new ChatCompletion();
  private final QueryEvidence evidence = new QueryEvidence(Aggregation.SUM,
      new DateRange(LocalDate.parse("2026-11-09"), LocalDate.parse("2026-11-15")),
      List.of());

  @Test
  void verifiedExplanationRetainsTextAndEvidenceDates() {
    var answer = completion.complete(new ExplanationOutcome.Verified("Verified text"), evidence);

    assertThat(answer.answer()).isEqualTo("Verified text");
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
    assertThat(answer.endDate()).isEqualTo("2026-11-15");
  }

  @Test
  void rejectedExplanationPreservesIncompleteResponse() {
    var answer = completion.complete(new ExplanationOutcome.Rejected(), evidence);

    assertThat(answer.answer())
        .isEqualTo("I retrieved Garmin readings but the model did not return a completed explanation.");
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
    assertThat(answer.endDate()).isEqualTo("2026-11-15");
  }

  @Test
  void initialBudgetLimitPreservesGuidance() {
    var answer = completion.complete(new ExplanationOutcome.InitialContextLimit(), evidence);

    assertThat(answer.answer()).contains("exceed the model context");
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
  }

  @Test
  void fallbackProducesDeterministicEvidenceSummary() {
    var answer = completion.complete(new ExplanationOutcome.FallbackRequired(), evidence);

    assertThat(answer.answer()).contains("Period: 2026-11-09 through 2026-11-15");
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
  }
}
