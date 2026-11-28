package com.garmin.analytics.chat.analytics;

import com.garmin.analytics.chat.model.DateRange;
import java.util.Objects;

/** Verified evidence with an optional date caption and a message for empty results. */
public record AnalysisResult<E extends AnalysisEvidence>(
    E evidence, DateRange dateRange, String noDataMessage) {

  public AnalysisResult {
    Objects.requireNonNull(evidence);
  }
}
