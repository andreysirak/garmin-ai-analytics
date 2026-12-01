package com.garmin.analytics.chat.ai.intent;

import com.garmin.analytics.chat.ai.intent.IntentOutput.ClarificationTarget;
import com.garmin.analytics.chat.model.QueryIntent;

/** Validated intent. Only analysis carries a query. */
public sealed interface AnalyticalIntent {

  record Analyze(QueryIntent query) implements AnalyticalIntent {}
  record Clarify(ClarificationTarget target) implements AnalyticalIntent {}
  record Unsupported(UnsupportedReason reason) implements AnalyticalIntent {}

  enum UnsupportedReason {
    RELATIONSHIP, UNSUPPORTED_METRIC, UNSUPPORTED_CALCULATION, HEALTH_ADVICE, OTHER
  }
}
