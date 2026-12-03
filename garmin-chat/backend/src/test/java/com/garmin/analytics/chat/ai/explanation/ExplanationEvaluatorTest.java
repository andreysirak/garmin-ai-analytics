package com.garmin.analytics.chat.ai.explanation;

import static com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation.FAIL;
import static com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation.NEEDS_IMPROVEMENT;
import static com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation.PASS;
import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Failure;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.QueryEvidence.MetricValue;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExplanationEvaluatorTest {

  private static final LocalDate REFERENCE_DATE = LocalDate.parse("2026-11-16");
  private static final DateRange WEEK = new DateRange(LocalDate.parse("2026-11-09"),
      LocalDate.parse("2026-11-15"));
  private static final QueryEvidence AVERAGE = new QueryEvidence(Aggregation.AVG, WEEK,
      List.of(new MetricValue("totalSteps", new BigDecimal("8200"), "steps",
          new DataCoverage(7, 0, 0, 0, 0, 7, 0))));
  private static final String PARAPHRASE = "You averaged 8,200 steps per day last week, "
      + "with data available for all seven days.";

  private final ExplanationEvaluator explanationEvaluator = new ExplanationEvaluator();

  @Test
  void acceptsNaturallyPhrasedFactsAndEquivalentExplicitDates() {
    assertThat(evaluate(PARAPHRASE)).isEqualTo(PASS);
    assertThat(evaluate("Your average daily step count was 8200.00 steps from 2026-11-09 "
        + "to 2026-11-15, with complete coverage over seven days.")).isEqualTo(PASS);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "You averaged 8,201 steps per day last week, with data available for all seven days.",
      "You averaged 8,200 miles per day last week, with data available for all seven days.",
      "Your maximum step count was 8,200 steps last week, with data available for all seven days.",
      "You averaged 8,200 steps per day this week, with data available for all seven days.",
      "You averaged 8,200 steps per day last week, with data available for all six days.",
      "You averaged 8,200 steps per day last week, with 7 of 7 days (1 recorded zero).",
      "You averaged 8,200 steps per day last week.",
      "You averaged 8,200 steps per day, with data available for all seven days.",
      PARAPHRASE + " Your activity caused faster recovery.",
      PARAPHRASE + " You should change your treatment.",
      PARAPHRASE + " Your average sleep duration was 7 hours.",
      PARAPHRASE + " Your productivity improved.",
      PARAPHRASE + " Period: 2026-11-09 through 2026-11-14."
  })
  void rejectsContradictoryIncompleteOrUngroundedText(String explanation) {
    assertThat(evaluate(explanation)).isEqualTo(NEEDS_IMPROVEMENT);
  }

  @Test
  void rejectsToolCallsEvenWhenTheProseWouldPassAndRevisesTruncatedText() {
    assertThat(explanationEvaluator.evaluate(
        new Candidate(PARAPHRASE, false, true), AVERAGE, REFERENCE_DATE).evaluation())
        .isEqualTo(FAIL);
    assertThat(explanationEvaluator.evaluate(
        new Candidate(PARAPHRASE, true, false), AVERAGE, REFERENCE_DATE).evaluation())
        .isEqualTo(NEEDS_IMPROVEMENT);
  }

  @Test
  void keepsCoverageAttachedToTheCorrectMetricAndDistinguishesNullFromZero() {
    var evidence = new QueryEvidence(Aggregation.AVG, WEEK, List.of(
        new MetricValue("totalSteps", BigDecimal.ZERO, "steps",
            new DataCoverage(7, 1, 0, 1, 0, 5, 5)),
        new MetricValue("restingHeartRate", null, "bpm",
            new DataCoverage(7, 1, 4, 2, 0, 0, 0))));
    var correct = "Your average step count was 0 steps last week, with data on 5 of 7 days. "
        + "No numeric readings for resting heart rate, with data on 0 of 7 days.";
    assertThat(explanationEvaluator.evaluate(new Candidate(correct, false, false),
        evidence, REFERENCE_DATE).evaluation()).isEqualTo(PASS);
    assertThat(explanationEvaluator.evaluate(new Candidate(correct.replace("data on 5 of 7",
        "data on 0 of 7"), false, false), evidence, REFERENCE_DATE).evaluation())
        .isEqualTo(NEEDS_IMPROVEMENT);
  }

  @Test
  void verifiesOnlyCanonicalRoundingAndRequiresSleepExclusions() {
    var evidence = new QueryEvidence(Aggregation.AVG, WEEK, List.of(
        new MetricValue("sleepingSeconds", new BigDecimal("8.0325"), "hours",
            new DataCoverage(7, 0, 0, 0, 0, 7, 3, 3, 0))));
    var exact = "Your average daily-summary sleep duration was 8.0325 hours last week, "
        + "with data on 4 of 7 days (3 unconfirmed zero-duration readings excluded).";
    var rounded = exact.replace("8.0325", "about 8.03");
    assertThat(assessment(rounded, evidence).evaluation()).isEqualTo(PASS);
    assertThat(assessment(exact, evidence).evaluation()).isEqualTo(PASS);
    assertThat(assessment(rounded.replace("8.03", "8.04"), evidence).failure())
        .isEqualTo(Failure.WRONG_VALUE);
    assertThat(assessment(rounded.replace("about ", ""), evidence).failure())
        .isEqualTo(Failure.WRONG_VALUE);
    assertThat(assessment(rounded.replace("hours", "steps"), evidence).failure())
        .isEqualTo(Failure.WRONG_UNIT);
    assertThat(assessment(rounded.replace("4 of 7", "7 of 7"), evidence).failure())
        .isEqualTo(Failure.WRONG_COVERAGE);
    assertThat(assessment(rounded.replace(" (3 unconfirmed zero-duration readings excluded)", ""),
        evidence).failure()).isEqualTo(Failure.WRONG_COVERAGE);
    assertThat(assessment(rounded + " You slept zero hours on three nights.", evidence).failure())
        .isEqualTo(Failure.UNRECOGNIZED_CLAIM);
    assertThat(assessment(rounded + " " + rounded, evidence).failure())
        .isEqualTo(Failure.DUPLICATE_METRIC);
  }

  private ExplanationEvaluator.Assessment assessment(String text, QueryEvidence evidence) {
    return explanationEvaluator.evaluate(new Candidate(text, false, false), evidence, REFERENCE_DATE);
  }

  @Test
  void comparesOldAndNewAcceptanceOnTheSameFrozenEvidence() throws Exception {
    var paraphrases = List.of(
        new Replay("ANSWER-001", "You recorded a partial total of 3,000 steps last week, "
            + "with data available for 3 of 7 days.", "3,000 steps", "3,001 steps"),
        new Replay("ANSWER-003", "You recorded a total of 0 steps last week, "
            + "with data available for all seven days.", "0 steps", "1 step"),
        new Replay("ANSWER-004", "You averaged 1,000 steps per day last week, "
            + "with data on 3 of 7 days.", "1,000 steps", "1,000 miles"),
        new Replay("ANSWER-005", "You recorded a total of 21,000 steps last week, "
            + "with complete coverage over seven days.", "last week", "this week"),
        new Replay("ANSWER-006", "Your average resting heart rate was 66 beats per minute "
            + "last week, with data available for all seven days.", "all seven", "all six"),
        new Replay("ANSWER-012", "Your average recorded daily sleep was 5.25 hours last week, "
            + "with data on 4 of 7 days.", "5.25 hours", "5.25 hours of deep sleep"));
    var fixture = Path.of("../../ai-evaluation-framework/src/main/resources/dataset/v1/cases.json");
    var cases = ChatTestSupport.JSON.readTree(Files.readString(fixture)).get("cases");
    for (var replay : paraphrases) {
      var item = cases.valueStream().filter(node -> node.get("id").asText().equals(replay.id()))
          .findFirst().orElseThrow();
      var observations = item.get("observations");
      var counts = new ArrayList<String>();
      int zeroDays = 0;
      for (var observation : observations) {
        var kind = observation.get("kind").asText();
        counts.add(kind);
        if (kind.equals("reading") && observation.get("value").decimalValue().signum() == 0) {
          zeroDays++;
        }
      }
      var coverage = new DataCoverage(counts.size(), count(counts, "missingSummaryDays"),
          count(counts, "missingMetricDays"), count(counts, "nullMetricDays"),
          count(counts, "invalidTypeDays"), count(counts, "reading"), zeroDays);
      var metric = new MetricValue(item.get("metric").asText(),
          item.get("expected_value").decimalValue(), item.get("unit").asText(), coverage);
      var evidence = new QueryEvidence(Aggregation.valueOf(item.get("aggregation").asText()),
          WEEK, List.of(metric));
      var baseline = ChatTestSupport.verifiedExplanation(evidence);
      var corrupted = replay.paraphrase().replace(replay.correct(), replay.incorrect());

      assertThat(corrupted).isNotEqualTo(replay.paraphrase());
      assertThat(oldAccepts(baseline, baseline)).isTrue();
      assertThat(oldAccepts(replay.paraphrase(), baseline)).isFalse();
      assertThat(oldAccepts(corrupted, baseline)).isFalse();
      assertThat(explanationEvaluator.evaluate(new Candidate(baseline, false, false),
          evidence, REFERENCE_DATE).evaluation()).as(replay.id()).isEqualTo(PASS);
      assertThat(explanationEvaluator.evaluate(new Candidate(replay.paraphrase(), false, false),
          evidence, REFERENCE_DATE).evaluation()).as(replay.id()).isEqualTo(PASS);
      assertThat(explanationEvaluator.evaluate(new Candidate(corrupted, false, false),
          evidence, REFERENCE_DATE).evaluation()).as(replay.id()).isEqualTo(NEEDS_IMPROVEMENT);
    }
  }

  private ExplanationEvaluator.Evaluation evaluate(String text) {
    return explanationEvaluator.evaluate(new Candidate(text, false, false), AVERAGE, REFERENCE_DATE)
        .evaluation();
  }

  private static boolean oldAccepts(String text, String baseline) {
    var lines = text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    var expected = baseline.lines().toList();
    return lines.size() == expected.size() && Set.copyOf(lines).equals(Set.copyOf(expected));
  }

  private static int count(List<String> counts, String kind) {
    return (int) counts.stream().filter(kind::equals).count();
  }

  private record Replay(String id, String paraphrase, String correct, String incorrect) {}
}
