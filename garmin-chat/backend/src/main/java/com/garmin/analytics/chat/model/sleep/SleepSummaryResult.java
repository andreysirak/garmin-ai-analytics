package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.LocalDate;

public record SleepSummaryResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage,
    Statistics sleepDurationSeconds, Statistics overallScorePoints) {

  /** Measurements use the units named by the parent field. Missing rows are counted in coverage. */
  @JsonInclude(JsonInclude.Include.ALWAYS)
  public record Statistics(
      BigDecimal average, Long minimum, Long maximum, int availableDays,
      int missingPropertyDays, int jsonNullDays, int invalidValueDays, int zeroDays) {}
}
