package com.garmin.analytics.chat.ai.intent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent.UnsupportedReason;
import com.garmin.analytics.chat.model.AnalyticsSelection;

@JsonPropertyOrder({"outcome", "selection", "target", "question", "reason"})
public record IntentOutput(
    @JsonProperty(value = "outcome", required = true) Outcome outcome,
    AnalyticsSelection selection,
    ClarificationTarget target,
    String question,
    UnsupportedReason reason) {

  public enum Outcome { ANALYZE, CLARIFY, UNSUPPORTED }

  public enum ClarificationTarget { METRIC, CALCULATION, PERIOD, GOAL }
}
