package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record SleepStressResult(
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage, List<Day> days) {

  public SleepStressResult {
    days = List.copyOf(days);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Day(
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
      boolean recorded,
      BigDecimal averageSleepStress) {}
}
