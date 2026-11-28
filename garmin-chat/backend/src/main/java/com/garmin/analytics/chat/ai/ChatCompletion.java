package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.routing.RoutingDecision.UnsupportedReason;
import com.garmin.analytics.chat.analytics.AnalysisResult;
import com.garmin.analytics.chat.model.ChatAnswer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ChatCompletion {

  private static final Logger log = LoggerFactory.getLogger(ChatCompletion.class);

  public ChatAnswer clarify(String question) {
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

  public ChatAnswer noData(AnalysisResult<?> result) {
    return complete("no_data", result.noDataMessage(), result);
  }

  public ChatAnswer analysis(String answer, AnalysisResult<?> result, boolean truncated) {
    if (answer == null || answer.isBlank() || truncated) {
      return failed("I retrieved Garmin readings but couldn't complete the answer.", result);
    }
    return complete("analyzed", answer, result);
  }

  public ChatAnswer evidenceContextLimit(AnalysisResult<?> result) {
    return failed("The complete question and Garmin evidence exceed the model context. "
        + "Please shorten your question or choose fewer metrics.", result);
  }

  public ChatAnswer unexpectedToolCall(AnalysisResult<?> result) {
    return failed("I retrieved Garmin readings but the model did not return "
        + "a completed explanation.", result);
  }

  public ChatAnswer failed(String message, AnalysisResult<?> result) {
    return complete("incomplete", message, result);
  }

  public void executionFailed(boolean evidenceAvailable) {
    log.info("chat_completion status=failed evidence_available={}", evidenceAvailable);
  }

  private static ChatAnswer complete(String outcome, String text, AnalysisResult<?> result) {
    log.info("chat_completion status={} evidence_available={}", outcome, result != null);
    var range = result == null ? null : result.dateRange();
    return range == null ? new ChatAnswer(text, null, null)
        : new ChatAnswer(text, range.startDate(), range.endDate());
  }
}
