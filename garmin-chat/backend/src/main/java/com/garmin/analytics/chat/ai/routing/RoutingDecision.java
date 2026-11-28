package com.garmin.analytics.chat.ai.routing;

import com.garmin.analytics.chat.analytics.AnalysisRequest;

/** Validated routing decisions. Only Analyze carries executable parameters. */
public sealed interface RoutingDecision {

  record Analyze(AnalysisRequest request) implements RoutingDecision {}
  record Clarify(String question) implements RoutingDecision {}
  record Unsupported(UnsupportedReason reason) implements RoutingDecision {}

  enum UnsupportedReason {
    RELATIONSHIP, UNSUPPORTED_METRIC, UNSUPPORTED_CALCULATION, HEALTH_ADVICE, OTHER
  }
}
