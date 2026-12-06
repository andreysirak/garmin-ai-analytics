package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult.Scores;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult.Stages;
import java.math.BigDecimal;
import java.time.LocalDate;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record SleepByDateResult(
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate calendarDate,
    boolean recorded,
    Long sleepDurationSeconds, Scores scores, Stages stages, Schedule schedule,
    BigDecimal averageSleepStress, Respiration respiration, Long totalNapSeconds) {}
