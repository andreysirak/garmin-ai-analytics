package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ReviewedExplanation;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent.UnsupportedReason;
import com.garmin.analytics.chat.ai.intent.IntentOutput.ClarificationTarget;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ChatCompletion {

  private static final Logger log = LoggerFactory.getLogger(ChatCompletion.class);
  private final ChatDiagnostics diagnostics;

  public ChatCompletion() {
    this(null);
  }

  @Autowired
  public ChatCompletion(ChatDiagnostics diagnostics) {
    this.diagnostics = diagnostics;
  }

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

  public ChatAnswer noData(QueryEvidence evidence) {
    boolean noSummaries = evidence.metrics().stream()
        .allMatch(metric -> metric.coverage().summaryDays() == 0);
    if (evidence.metrics().stream().anyMatch(metric ->
        metric.coverage().unconfirmedZeroDays() > 0 || metric.coverage().invalidValueDays() > 0)) {
      return complete("no_data", VerifiedSummaryFormatter.format(evidence), evidence);
    }
    var message = noSummaries ? "No Garmin daily summaries are available for this period."
        : "Garmin summaries are available, but none contain a numeric reading "
            + "for the requested metrics. Coverage is 0 of " + evidence.dateRange().inclusiveDays()
            + " days.";
    return complete("no_data", message, evidence);
  }

  public ChatAnswer failed(String message, QueryEvidence evidence) {
    return complete("incomplete", message, evidence);
  }

  public ChatAnswer reviewed(ReviewedExplanation result) {
    return switch (result.evaluation()) {
      case PASS -> analysis(result.verifiedText(), result.evidence());
      case NEEDS_IMPROVEMENT, FAIL -> fallback(result.evidence());
    };
  }

  public ChatAnswer analysis(String answer, QueryEvidence evidence) {
    return complete("analyzed", answer, evidence);
  }

  public ChatAnswer fallback(QueryEvidence evidence) {
    return complete("verified_fallback", VerifiedSummaryFormatter.format(evidence), evidence);
  }

  public ChatAnswer evidenceContextLimit(QueryEvidence evidence) {
    return failed("The complete question and Garmin evidence exceed the model context. "
        + "Please shorten your question or choose fewer metrics.", evidence);
  }

  public ChatAnswer unexpectedToolCall(QueryEvidence evidence) {
    return failed("I retrieved Garmin readings but the model did not return "
        + "a completed explanation.", evidence);
  }

  private ChatAnswer complete(String outcome, String text, QueryEvidence evidence) {
    if (diagnostics != null) {
      diagnostics.record("final_answer", Map.of("status", outcome, "answer", text));
    }
    log.info("chat_completion status={} evidence_available={}", outcome, evidence != null);
    var range = evidence == null ? null : evidence.dateRange();
    return range == null ? new ChatAnswer(text, null, null)
        : new ChatAnswer(text, range.startDate(), range.endDate());
  }
}
