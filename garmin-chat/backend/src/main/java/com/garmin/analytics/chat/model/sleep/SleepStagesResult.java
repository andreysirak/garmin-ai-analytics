package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record SleepStagesResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage, List<Day> days) {

  public SleepStagesResult {
    days = List.copyOf(days);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Day(
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
      @JsonInclude(JsonInclude.Include.ALWAYS) SleepSource source,
      Stages stages,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SleepFieldIssue> unavailableFields) {

    public Day {
      unavailableFields = Map.copyOf(unavailableFields);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Stages(
      Long deepSeconds, Long lightSeconds, Long remSeconds, Long awakeSeconds,
      Long unmeasurableSeconds) {}
}
