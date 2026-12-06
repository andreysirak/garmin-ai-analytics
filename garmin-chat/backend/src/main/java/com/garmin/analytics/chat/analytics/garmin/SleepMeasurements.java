package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;

import com.garmin.analytics.chat.analytics.garmin.GarminSleepPayload.Field;
import com.garmin.analytics.chat.analytics.garmin.GarminSleepPayload.Score;
import com.garmin.analytics.chat.analytics.garmin.GarminSleepPayload.SleepScores;
import com.garmin.analytics.chat.model.sleep.SleepFieldIssue;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult.Scores;
import com.garmin.analytics.chat.model.sleep.SleepSource;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult.Stages;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** Converts decoded Garmin readings into measurements and their availability for one day. */
final class SleepMeasurements {

  static final String DURATION = "sleepDurationSeconds";
  static final String OVERALL_SCORE = "scores.overallScorePoints";

  private static final long MIN_EPOCH_MILLIS = Instant.parse("0001-01-01T00:00:00Z").toEpochMilli();
  private static final long MAX_EPOCH_MILLIS =
      Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli();

  private final GarminSleepPayload payload;
  private final Map<String, SleepFieldIssue> issues = new HashMap<>();

  SleepMeasurements(GarminSleepPayload payload) {
    this.payload = payload;
  }

  Map<String, SleepFieldIssue> issues() {
    return Map.copyOf(issues);
  }

  SleepFieldIssue issue(String field) {
    return issues.get(field);
  }

  SleepSource source() {
    if (payload == null) {
      return null;
    }
    return new SleepSource(
        value("source.garminSleepId", payload.id(), id -> id > 0),
        garminCalendarDate(),
        value("source.sleepFromDevice", payload.sleepFromDevice()));
  }

  Long sleepDurationSeconds() {
    return payload == null ? null : seconds(DURATION, payload.sleepTimeSeconds());
  }

  Long overallScorePoints() {
    return payload == null ? null : scoreValue(OVERALL_SCORE, SleepScores::overall);
  }

  Scores scores() {
    if (payload == null || value("scores", payload.sleepScores()) == null) {
      return null;
    }
    return new Scores(overallScorePoints(), qualifier("overallQualifier", SleepScores::overall),
        scoreValue("scores.deepPercentage", SleepScores::deepPercentage),
        qualifier("deepPercentageQualifier", SleepScores::deepPercentage),
        scoreValue("scores.lightPercentage", SleepScores::lightPercentage),
        qualifier("lightPercentageQualifier", SleepScores::lightPercentage),
        scoreValue("scores.remPercentage", SleepScores::remPercentage),
        qualifier("remPercentageQualifier", SleepScores::remPercentage),
        qualifier("totalDurationQualifier", SleepScores::totalDuration),
        qualifier("stressQualifier", SleepScores::stress),
        qualifier("awakeCountQualifier", SleepScores::awakeCount),
        qualifier("restlessnessQualifier", SleepScores::restlessness));
  }

  Stages stages() {
    if (payload == null) {
      return null;
    }
    return new Stages(seconds("stages.deepSeconds", payload.deepSleepSeconds()),
        seconds("stages.lightSeconds", payload.lightSleepSeconds()),
        seconds("stages.remSeconds", payload.remSleepSeconds()),
        seconds("stages.awakeSeconds", payload.awakeSleepSeconds()),
        seconds("stages.unmeasurableSeconds", payload.unmeasurableSleepSeconds()));
  }

  Schedule schedule() {
    if (payload == null) {
      return null;
    }
    return new Schedule(instant("schedule.sleepStartUtc", payload.sleepStartTimestampGMT()),
        instant("schedule.sleepEndUtc", payload.sleepEndTimestampGMT()),
        wallTime(instant("schedule.sleepStartLocal", payload.sleepStartTimestampLocal())),
        wallTime(instant("schedule.sleepEndLocal", payload.sleepEndTimestampLocal())));
  }

  BigDecimal averageSleepStress() {
    return payload == null ? null : decimal("averageSleepStress", payload.avgSleepStress());
  }

  Respiration respiration() {
    if (payload == null) {
      return null;
    }
    return new Respiration(
        decimal("respiration.averageBreathsPerMinute", payload.averageRespirationValue()),
        decimal("respiration.lowestBreathsPerMinute", payload.lowestRespirationValue()),
        decimal("respiration.highestBreathsPerMinute", payload.highestRespirationValue()));
  }

  Long totalNapSeconds() {
    return payload == null ? null : seconds("totalNapSeconds", payload.napTimeSeconds());
  }

  private Long seconds(String name, Field<Long> field) {
    return value(name, field, seconds -> seconds >= 0);
  }

  private BigDecimal decimal(String name, Field<BigDecimal> field) {
    return value(name, field, number -> number.signum() >= 0);
  }

  private Long scoreValue(String name, Function<SleepScores, Field<Score>> component) {
    return value(name, payload.sleepScores().flatMap(component).flatMap(Score::value),
        score -> score >= 0 && score <= 100);
  }

  private String qualifier(String name, Function<SleepScores, Field<Score>> component) {
    var field = payload.sleepScores().flatMap(component).flatMap(Score::qualifierKey);
    return value("scores." + name, field,
        qualifier -> !qualifier.isBlank());
  }

  private LocalDate garminCalendarDate() {
    String name = "source.garminCalendarDate";
    String date = value(name, payload.calendarDate());
    try {
      return date == null ? null : LocalDate.parse(date);
    } catch (DateTimeParseException invalidDate) {
      issues.put(name, INVALID_VALUE);
      return null;
    }
  }

  private Instant instant(String name, Field<Long> field) {
    Long millis = value(name, field, time -> time >= MIN_EPOCH_MILLIS && time <= MAX_EPOCH_MILLIS);
    return millis == null ? null : Instant.ofEpochMilli(millis);
  }

  private static LocalDateTime wallTime(Instant encoded) {
    // Garmin encodes the wall-clock components as epoch milliseconds on a UTC timeline.
    return encoded == null ? null : LocalDateTime.ofInstant(encoded, ZoneOffset.UTC);
  }

  private <T> T value(String name, Field<T> field) {
    return value(name, field, ignored -> true);
  }

  private <T> T value(String name, Field<T> field, Predicate<T> valid) {
    if (field.issue() != null) {
      issues.put(name, field.issue());
      return null;
    }
    if (!valid.test(field.value())) {
      issues.put(name, INVALID_VALUE);
      return null;
    }
    return field.value();
  }
}
