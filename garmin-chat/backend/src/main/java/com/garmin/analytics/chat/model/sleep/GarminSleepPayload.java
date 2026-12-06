package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

/** Recorded Garmin sleep measurements stored in staging. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GarminSleepPayload(
    Long id, String calendarDate, Boolean sleepFromDevice,
    Long sleepTimeSeconds, SleepScores sleepScores, Long deepSleepSeconds,
    Long lightSleepSeconds, Long remSleepSeconds, Long awakeSleepSeconds,
    Long unmeasurableSleepSeconds, Long sleepStartTimestampGMT, Long sleepEndTimestampGMT,
    Long sleepStartTimestampLocal, Long sleepEndTimestampLocal, BigDecimal avgSleepStress,
    BigDecimal averageRespirationValue, BigDecimal lowestRespirationValue,
    BigDecimal highestRespirationValue, Long napTimeSeconds) {

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record SleepScores(
      Score overall, Score deepPercentage, Score lightPercentage, Score remPercentage,
      Score totalDuration, Score stress, Score awakeCount, Score restlessness) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Score(Long value, String qualifierKey) {}
}
