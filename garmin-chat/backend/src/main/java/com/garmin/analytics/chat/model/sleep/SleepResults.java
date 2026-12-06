package com.garmin.analytics.chat.model.sleep;

import com.garmin.analytics.chat.model.DateRange;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Results from Garmin daily sleep, attributed to the staging calendar date. */
public final class SleepResults {

  private SleepResults() {}

  public enum Availability {
    AVAILABLE, MISSING_RECORD, MISSING_PROPERTY, JSON_NULL, INVALID_VALUE
  }

  /** A reading has a value exactly when it is available. Zero can be an available value. */
  public record Observation<T>(Availability availability, T value) {

    public Observation {
      Objects.requireNonNull(availability);
      if ((availability == Availability.AVAILABLE) != (value != null)) {
        throw new IllegalArgumentException("Only available observations must have a value");
      }
    }
  }

  public record Source(
      String table, Observation<Long> garminSleepId, Observation<LocalDate> garminCalendarDate,
      Observation<Boolean> sleepFromDevice) {}

  /** The source is present when a staging row exists. The date is always the staging key. */
  public record SleepDay<T>(LocalDate calendarDate, Source source, T measurements) {}

  public record RecordCoverage(int expectedDays, int availableDays, int missingDays) {}

  /** One item per requested day in ascending order, including dates without a staging row. */
  public record SleepSeries<T>(DateRange range, RecordCoverage coverage, List<SleepDay<T>> days) {

    public SleepSeries {
      days = List.copyOf(days);
    }
  }

  /** Missing days include absent rows, absent properties and JSON nulls. */
  public record ObservationCoverage(
      int expectedDays, int availableDays, int missingDays, int missingRecordDays,
      int missingPropertyDays, int jsonNullDays, int invalidValueDays, int zeroDays) {}

  /** Average, minimum and maximum use the units named by the parent field. */
  public record Statistics(
      BigDecimal average, Long minimum, Long maximum, ObservationCoverage coverage) {}

  public record SummaryDay(Observation<Long> sleepDurationSeconds,
                           Observation<Long> overallScorePoints) {}

  public record SleepSummary(
      SleepSeries<SummaryDay> daily, Statistics sleepDurationSeconds,
      Statistics overallScorePoints) {}

  public record SleepDetails(
      Observation<Long> sleepDurationSeconds, Scores scores, Stages stages, Schedule schedule,
      Stress stress, Respiration respiration, Naps naps) {}

  public record ScoredQualifier(Observation<Long> value, Observation<String> qualifierKey) {}

  /** The overall value is in Garmin score points. Stage values are percentages from 0 to 100. */
  public record Scores(
      ScoredQualifier overallScorePoints, ScoredQualifier deepPercentage,
      ScoredQualifier lightPercentage, ScoredQualifier remPercentage,
      Observation<String> totalDurationQualifier, Observation<String> stressQualifier,
      Observation<String> awakeCountQualifier, Observation<String> restlessnessQualifier) {}

  public record Stages(
      Observation<Long> deepSeconds, Observation<Long> lightSeconds, Observation<Long> remSeconds,
      Observation<Long> awakeSeconds, Observation<Long> unmeasurableSeconds) {}

  /** Garmin supplies UTC instants and local wall-clock values separately. */
  public record Schedule(
      Observation<Instant> sleepStartUtc, Observation<Instant> sleepEndUtc,
      Observation<LocalDateTime> sleepStartLocal, Observation<LocalDateTime> sleepEndLocal) {}

  /** Garmin's unitless average sleep stress reading for the night. */
  public record Stress(Observation<BigDecimal> averageSleepStress) {}

  public record Respiration(
      Observation<BigDecimal> averageBreathsPerMinute,
      Observation<BigDecimal> lowestBreathsPerMinute,
      Observation<BigDecimal> highestBreathsPerMinute) {}

  /** The staged contract supplies total nap seconds for the day. */
  public record Naps(Observation<Long> totalNapSeconds) {}
}
