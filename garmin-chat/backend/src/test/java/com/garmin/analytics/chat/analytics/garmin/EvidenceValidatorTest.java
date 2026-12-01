package com.garmin.analytics.chat.analytics.garmin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;

class EvidenceValidatorTest {

  private final DateRange range =
      new DateRange(LocalDate.parse("2026-11-09"), LocalDate.parse("2026-11-15"));
  private final QueryIntent intent = new QueryIntent(List.of(Metric.TOTAL_STEPS),
      Aggregation.SUM, range);
  private final EvidenceValidator evidenceValidator =
      new EvidenceValidator(new ChatDiagnostics(ChatTestSupport.JSON));

  @Test
  void retainsVerifiedDatesAndRecordedZero() {
    var evidence = evidenceValidator.verify(intent, List.of(ChatTestSupport.result(intent, "0")));

    assertThat(evidence.dateRange()).isEqualTo(range);
    assertThat(evidence.metrics().getFirst().value()).isZero();
    assertThat(evidence.metrics().getFirst().coverage().zeroDays()).isEqualTo(7);
  }

  @Test
  void verifiesAndProjectsEachResultInRequestedMetricOrder() {
    var query = new QueryIntent(List.of(Metric.TOTAL_STEPS, Metric.ACTIVE_KILOCALORIES),
        Aggregation.SUM, range);
    var steps = row(BigDecimal.ZERO, "steps", range, new DataCoverage(7, 0, 0, 0, 0, 7, 7));
    var energy = new MetricAggregation(Metric.ACTIVE_KILOCALORIES, Aggregation.SUM,
        null, "kcal", range, new DataCoverage(7, 0, 0, 7, 0, 0, 0));

    var evidence = evidenceValidator.verify(query, List.of(steps, energy));

    assertThat(evidence.metrics()).satisfiesExactly(
        reading -> {
          assertThat(reading.metric()).isEqualTo("totalSteps");
          assertThat(reading.value()).isZero();
        },
        reading -> {
          assertThat(reading.metric()).isEqualTo("activeKilocalories");
          assertThat(reading.value()).isNull();
          assertThat(reading.coverage().nullMetricDays()).isEqualTo(7);
        });
    assertThatThrownBy(() -> evidenceValidator.verify(query, List.of(energy, steps)))
        .isInstanceOf(DataRetrievalFailureException.class)
        .hasMessage("Garmin aggregation results do not match the query");
  }

  @ParameterizedTest
  @ValueSource(strings = {"incomplete", "unit", "dates", "coverage", "missing-value"})
  void rejectsEvidenceThatDoesNotMatchTheQuery(String mismatch) {
    var coverage = new DataCoverage(7, 0, 0, 0, 0, 7, 0);
    var readings = switch (mismatch) {
      case "incomplete" -> List.<MetricAggregation>of();
      case "unit" -> List.of(row(BigDecimal.ONE, "hours", range, coverage));
      case "dates" -> List.of(row(BigDecimal.ONE, "steps",
          new DateRange(range.startDate().minusDays(1), range.endDate()), coverage));
      case "coverage" -> List.of(row(BigDecimal.ONE, "steps", range,
          new DataCoverage(6, 0, 0, 0, 0, 6, 0)));
      case "missing-value" -> List.of(row(null, "steps", range, coverage));
      default -> throw new AssertionError("Unexpected test case");
    };

    assertThatThrownBy(() -> evidenceValidator.verify(intent, readings))
        .isInstanceOf(DataRetrievalFailureException.class);
  }

  private static MetricAggregation row(BigDecimal value, String unit, DateRange dates,
      DataCoverage coverage) {
    return new MetricAggregation(Metric.TOTAL_STEPS, Aggregation.SUM,
        value, unit, dates, coverage);
  }
}
