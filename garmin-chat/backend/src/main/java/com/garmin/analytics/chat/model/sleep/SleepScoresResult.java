package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record SleepScoresResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate,
    SleepRecordCoverage coverage, List<Day> days) {

  public SleepScoresResult {
    days = List.copyOf(days);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Day(
      @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
      @JsonInclude(JsonInclude.Include.ALWAYS) SleepSource source,
      Scores scores,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SleepFieldIssue> unavailableFields) {

    public Day {
      unavailableFields = Map.copyOf(unavailableFields);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Scores(
      Long overallScorePoints, String overallQualifier,
      Long deepPercentage, String deepPercentageQualifier,
      Long lightPercentage, String lightPercentageQualifier,
      Long remPercentage, String remPercentageQualifier,
      String totalDurationQualifier, String stressQualifier, String awakeCountQualifier,
      String restlessnessQualifier) {}
}
