package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ExplanationOutcome;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent.UnsupportedReason;
import com.garmin.analytics.chat.ai.intent.IntentOutput.ClarificationTarget;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryEvidence.MetricValue;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ChatCompletion {

  private static final Logger log = LoggerFactory.getLogger(ChatCompletion.class);

  public ChatAnswer clarify(ClarificationTarget target) {
    String question = switch (target) {
      case GOAL -> "Do you mean work productivity, physical activity, or something else?";
      case METRIC -> "Which Garmin metric would you like to summarize?";
      case CALCULATION -> "Which calculation should I use: total, average, minimum, or maximum?";
      case PERIOD -> "Which time period should I use?";
    };
    return complete("clarification", question, null);
  }

  public ChatAnswer unsupported(UnsupportedReason reason) {
    String message = switch (reason) {
      case RELATIONSHIP -> "Garmin chat can summarize individual metrics over a period. "
          + "It cannot determine relationships between metrics.";
      case UNSUPPORTED_METRIC -> "Garmin chat does not have a supported metric for that question.";
      case UNSUPPORTED_CALCULATION, OTHER ->
          "Garmin chat supports scalar summaries over one period. This analysis is unavailable.";
      case HEALTH_ADVICE -> "Garmin summaries cannot answer a medical or health advice question.";
    };
    return complete("unsupported", message, null);
  }

  public ChatAnswer complete(ExplanationOutcome explanation, QueryEvidence evidence) {
    return switch (explanation) {
      case ExplanationOutcome.Verified verified -> analysis(verified.text(), evidence);
      case ExplanationOutcome.FallbackRequired ignored -> fallback(evidence);
      case ExplanationOutcome.Rejected ignored -> unexpectedToolCall(evidence);
      case ExplanationOutcome.InitialContextLimit ignored -> evidenceContextLimit(evidence);
    };
  }

  public ChatAnswer noData(QueryEvidence evidence) {
    boolean noSummaries = evidence.metrics().stream()
        .allMatch(metric -> metric.coverage().summaryDays() == 0);
    var message = noSummaries ? "No Garmin daily summaries are available for this period."
        : "Garmin summaries are available, but none contain a numeric reading "
            + "for the requested metrics. Coverage is 0 of " + evidence.dateRange().inclusiveDays()
            + " days.";
    return complete("no_data", message, evidence);
  }

  public ChatAnswer failed(String message, QueryEvidence evidence) {
    return complete("incomplete", message, evidence);
  }

  public ChatAnswer analysis(String answer, QueryEvidence evidence) {
    return complete("analyzed", answer, evidence);
  }

  public ChatAnswer fallback(QueryEvidence evidence) {
    return complete("verified_fallback", verifiedSummary(evidence), evidence);
  }

  public ChatAnswer evidenceContextLimit(QueryEvidence evidence) {
    return failed("The complete question and Garmin evidence exceed the model context. "
        + "Please shorten your question or choose fewer metrics.", evidence);
  }

  public ChatAnswer unexpectedToolCall(QueryEvidence evidence) {
    return failed("I retrieved Garmin readings but the model did not return "
        + "a completed explanation.", evidence);
  }

  private static String verifiedSummary(QueryEvidence evidence) {
    var sentences = new StringJoiner("\n");
    for (var metric : evidence.metrics()) {
      sentences.add(summarize(metric, evidence.aggregation()));
    }
    sentences.add("Period: " + evidence.dateRange().startDate() + " through "
        + evidence.dateRange().endDate() + " (inclusive).");
    return sentences.toString();
  }

  private static String summarize(MetricValue metric, Aggregation aggregation) {
    var coverage = metric.coverage();
    var name = Metric.fromField(metric.metric()).orElseThrow().meaning();
    if (metric.value() == null) {
      return "No numeric readings for " + name + ". " + describeCoverage(coverage);
    }
    var calculation = switch (aggregation) {
      case AVG -> "Average";
      case MAX -> "Maximum";
      case MIN -> "Minimum";
      case SUM -> coverage.complete() ? "Total" : "Partial total";
    };
    var value = metric.value().stripTrailingZeros().toPlainString();
    return calculation + " for " + name + ": " + value + " "
        + metric.unit() + ". " + describeCoverage(coverage);
  }

  private static String describeCoverage(DataCoverage coverage) {
    var counts = new ArrayList<String>();
    addCount(counts, coverage.missingSummaryDays(), "missing summary day");
    addCount(counts, coverage.missingMetricDays(), "absent field");
    addCount(counts, coverage.nullMetricDays(), "null reading");
    addCount(counts, coverage.invalidTypeDays(), "invalid reading");
    addCount(counts, coverage.zeroDays(), "recorded zero");
    return "Coverage: " + coverage.daysWithData() + " of " + coverage.expectedDays()
        + " days with numeric data"
        + (counts.isEmpty() ? "" : " (" + String.join(", ", counts) + ")")
        + ".";
  }

  private static void addCount(List<String> counts, int count, String label) {
    if (count > 0) {
      counts.add(count + " " + label + (count == 1 ? "" : "s"));
    }
  }

  private static ChatAnswer complete(String outcome, String text, QueryEvidence evidence) {
    log.info("chat_completion status={} evidence_available={}", outcome, evidence != null);
    var range = evidence == null ? null : evidence.dateRange();
    return range == null ? new ChatAnswer(text, null, null)
        : new ChatAnswer(text, range.startDate(), range.endDate());
  }
}
