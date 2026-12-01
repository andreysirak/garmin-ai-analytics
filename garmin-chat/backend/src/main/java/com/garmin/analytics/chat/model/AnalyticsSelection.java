package com.garmin.analytics.chat.model;

import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import java.util.List;

/** Unvalidated metric, calculation and period parameters from model intent. */
public record AnalyticsSelection(
    List<String> metrics, Aggregation aggregation, PeriodSelection period) {

  public AnalyticsSelection {
    metrics = metrics == null ? null : List.copyOf(metrics);
  }
}
