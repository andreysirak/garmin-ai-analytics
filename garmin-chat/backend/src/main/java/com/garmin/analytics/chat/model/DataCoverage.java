package com.garmin.analytics.chat.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Day counts for one metric. Zeros and numeric value exclusions are counted within daysWithData. */
public record DataCoverage(
    int expectedDays, int missingSummaryDays, int missingMetricDays, int nullMetricDays,
    int invalidTypeDays, int daysWithData, int zeroDays, int unconfirmedZeroDays,
    int invalidValueDays) {

  public DataCoverage(int expectedDays, int missingSummaryDays, int missingMetricDays,
      int nullMetricDays, int invalidTypeDays, int daysWithData, int zeroDays) {
    this(expectedDays, missingSummaryDays, missingMetricDays, nullMetricDays, invalidTypeDays,
        daysWithData, zeroDays, 0, 0);
  }

  public DataCoverage {
    if (expectedDays < 1 || missingSummaryDays < 0 || missingMetricDays < 0 || nullMetricDays < 0
        || invalidTypeDays < 0 || daysWithData < 0 || zeroDays < 0 || zeroDays > daysWithData
        || unconfirmedZeroDays < 0 || unconfirmedZeroDays > zeroDays
        || invalidValueDays < 0 || invalidValueDays > daysWithData - zeroDays
        || (long) missingSummaryDays + missingMetricDays + nullMetricDays + invalidTypeDays
            + daysWithData != expectedDays) {
      throw new IllegalArgumentException("Coverage must partition the expected days exactly");
    }
  }

  @JsonProperty
  public int summaryDays() {
    return expectedDays - missingSummaryDays;
  }

  /** Missing excludes invalid types, which are reported separately. */
  @JsonProperty
  public int missingDays() {
    return missingSummaryDays + missingMetricDays + nullMetricDays;
  }

  @JsonProperty
  public int eligibleDays() {
    return daysWithData - unconfirmedZeroDays - invalidValueDays;
  }

  /** Complete coverage means every day supplies an eligible observation. */
  @JsonProperty
  public boolean complete() {
    return eligibleDays() == expectedDays;
  }
}
