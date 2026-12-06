package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record SleepScheduleResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage, List<Day> days) {

  public SleepScheduleResult {
    days = List.copyOf(days);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Day(
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
      @JsonInclude(JsonInclude.Include.ALWAYS) SleepSource source,
      Schedule schedule,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SleepFieldIssue> unavailableFields) {

    public Day {
      unavailableFields = Map.copyOf(unavailableFields);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Schedule(
      @JsonFormat(shape = JsonFormat.Shape.STRING) Instant sleepStartUtc,
      @JsonFormat(shape = JsonFormat.Shape.STRING) Instant sleepEndUtc,
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime sleepStartLocal,
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime sleepEndLocal) {}
}
