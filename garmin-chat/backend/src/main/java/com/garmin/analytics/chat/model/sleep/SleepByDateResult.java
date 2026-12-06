package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult.Scores;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult.Stages;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record SleepByDateResult(
    String sourceTable,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
    @JsonInclude(JsonInclude.Include.ALWAYS) SleepSource source,
    Long sleepDurationSeconds, Scores scores, Stages stages, Schedule schedule,
    BigDecimal averageSleepStress, Respiration respiration, Long totalNapSeconds,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, SleepFieldIssue> unavailableFields) {

  public SleepByDateResult {
    unavailableFields = Map.copyOf(unavailableFields);
  }
}
