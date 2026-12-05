package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import java.util.List;

/** Immutable data contracts between consecutive analysis stages. */
public final class AnalysisStages {
  private AnalysisStages() {}

  public record Request(String question, QueryIntent query, ChatExecutionContext execution) {}

  public record Aggregated(Request request, List<MetricAggregation> readings) {
    public Aggregated {
      readings = List.copyOf(readings);
    }
  }

  public record Verified(Request request, QueryEvidence evidence) {}

  public record Generated(Verified verified, Candidate candidate) {}
}
