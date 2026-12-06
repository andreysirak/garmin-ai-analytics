package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record SleepStressResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage, List<Day> days) {

  public SleepStressResult {
    days = List.copyOf(days);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Day(
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
      @JsonInclude(JsonInclude.Include.ALWAYS) SleepSource source,
      BigDecimal averageSleepStress,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SleepFieldIssue> unavailableFields) {

    public Day {
      unavailableFields = Map.copyOf(unavailableFields);
    }
  }
}
