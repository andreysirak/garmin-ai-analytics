package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.MISSING_PROPERTY;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.model.sleep.SleepFieldIssue;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult.Scores;
import com.garmin.analytics.chat.model.sleep.SleepSource;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult.Stages;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Component
class SleepPayloadMapper {

  static final String DURATION = "sleepDurationSeconds";
  static final String OVERALL_SCORE = "scores.overallScorePoints";

  private final ObjectReader reader;

  SleepPayloadMapper(ObjectMapper mapper) {
    this.reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
        DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  }

  Readings read(SleepRow row) {
    if (row == null) {
      return new Readings(null);
    }

    if (row.projectedJson() == null) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON projection is absent.");
    }
    JsonNode root;
    try {
      root = reader.readTree(row.projectedJson());
    } catch (JacksonException failure) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON projection is unreadable.",
          failure);
    }
    if (root == null || !root.isObject()) {
      throw new MalformedSleepDataException(row.calendarDate(), "Expected a JSON object.");
    }
    return new Readings(root);
  }

  static final class Readings {

    // Use the same four-digit calendar range as the analytics API.
    private static final long MIN_EPOCH_MILLIS = Instant.parse("0001-01-01T00:00:00Z")
        .toEpochMilli();
    private static final long MAX_EPOCH_MILLIS = Instant.parse("9999-12-31T23:59:59.999Z")
        .toEpochMilli();

    private final JsonNode root;
    // Each Readings is used for one row within one operation. Track only fields that it reads.
    private final Map<String, SleepFieldIssue> issues = new HashMap<>();

    private Readings(JsonNode root) {
      this.root = root;
    }

    Map<String, SleepFieldIssue> issues() {
      return Map.copyOf(issues);
    }

    SleepFieldIssue issue(String field) {
      return issues.get(field);
    }

    SleepSource source() {
      if (root == null) {
        return null;
      }
      return new SleepSource(
          read("source.garminSleepId", node -> integer(node, 1, Long.MAX_VALUE), "id"),
          read("source.garminCalendarDate", Readings::calendarDate, "calendarDate"),
          read("source.sleepFromDevice", node -> node.isBoolean() ? node.asBoolean() : null,
              "sleepFromDevice"));
    }

    Long sleepDurationSeconds() {
      return seconds(DURATION, "sleepTimeSeconds");
    }

    Long overallScorePoints() {
      return scoreValue(OVERALL_SCORE, "overall");
    }

    Scores scores() {
      if (read("scores", node -> node.isObject() ? node : null, "sleepScores") == null) {
        return null;
      }
      return new Scores(overallScorePoints(), qualifier("overallQualifier", "overall"),
          scoreValue("scores.deepPercentage", "deepPercentage"),
          qualifier("deepPercentageQualifier", "deepPercentage"),
          scoreValue("scores.lightPercentage", "lightPercentage"),
          qualifier("lightPercentageQualifier", "lightPercentage"),
          scoreValue("scores.remPercentage", "remPercentage"),
          qualifier("remPercentageQualifier", "remPercentage"),
          qualifier("totalDurationQualifier", "totalDuration"),
          qualifier("stressQualifier", "stress"),
          qualifier("awakeCountQualifier", "awakeCount"),
          qualifier("restlessnessQualifier", "restlessness"));
    }

    Stages stages() {
      if (root == null) {
        return null;
      }
      return new Stages(seconds("stages.deepSeconds", "deepSleepSeconds"),
          seconds("stages.lightSeconds", "lightSleepSeconds"),
          seconds("stages.remSeconds", "remSleepSeconds"),
          seconds("stages.awakeSeconds", "awakeSleepSeconds"),
          seconds("stages.unmeasurableSeconds", "unmeasurableSleepSeconds"));
    }

    Schedule schedule() {
      if (root == null) {
        return null;
      }
      return new Schedule(
          read("schedule.sleepStartUtc", Readings::instant, "sleepStartTimestampGMT"),
          read("schedule.sleepEndUtc", Readings::instant, "sleepEndTimestampGMT"),
          read("schedule.sleepStartLocal", Readings::wallTime, "sleepStartTimestampLocal"),
          read("schedule.sleepEndLocal", Readings::wallTime, "sleepEndTimestampLocal"));
    }

    BigDecimal averageSleepStress() {
      return read("averageSleepStress", Readings::nonnegativeDecimal, "avgSleepStress");
    }

    Respiration respiration() {
      if (root == null) {
        return null;
      }
      return new Respiration(
          read("respiration.averageBreathsPerMinute", Readings::nonnegativeDecimal,
              "averageRespirationValue"),
          read("respiration.lowestBreathsPerMinute", Readings::nonnegativeDecimal,
              "lowestRespirationValue"),
          read("respiration.highestBreathsPerMinute", Readings::nonnegativeDecimal,
              "highestRespirationValue"));
    }

    Long totalNapSeconds() {
      return seconds("totalNapSeconds", "napTimeSeconds");
    }

    private Long seconds(String resultField, String garminField) {
      return read(resultField, node -> integer(node, 0, Long.MAX_VALUE), garminField);
    }

    private Long scoreValue(String resultField, String component) {
      return read(resultField, node -> integer(node, 0, 100), "sleepScores", component, "value");
    }

    private String qualifier(String resultField, String component) {
      return read("scores." + resultField,
          node -> node.isString() && !node.asString().isBlank() ? node.asString() : null,
          "sleepScores", component, "qualifierKey");
    }

    private <T> T read(String resultField, Function<JsonNode, T> convert, String... path) {
      if (root == null) {
        return null;
      }
      JsonNode node = root;
      for (String field : path) {
        if (!node.isObject()) {
          issues.put(resultField, INVALID_VALUE);
          return null;
        }
        node = node.get(field);
        if (node == null || node.isNull()) {
          issues.put(resultField, node == null ? MISSING_PROPERTY : JSON_NULL);
          return null;
        }
      }

      T value;
      try {
        value = convert.apply(node);
      } catch (DateTimeException invalidDateOrTime) {
        value = null;
      }
      if (value == null) {
        issues.put(resultField, INVALID_VALUE);
      }
      return value;
    }

    private static Long integer(JsonNode node, long min, long max) {
      if (!node.isIntegralNumber() || !node.canConvertToLong()) {
        return null;
      }
      long value = node.asLong();
      return value >= min && value <= max ? value : null;
    }

    private static LocalDate calendarDate(JsonNode node) {
      return node.isString() ? LocalDate.parse(node.asString()) : null;
    }

    private static BigDecimal nonnegativeDecimal(JsonNode node) {
      if (!node.isNumber()) {
        return null;
      }
      BigDecimal value = node.decimalValue();
      return value.signum() >= 0 ? value : null;
    }

    private static Instant instant(JsonNode node) {
      Long millis = integer(node, MIN_EPOCH_MILLIS, MAX_EPOCH_MILLIS);
      return millis == null ? null : Instant.ofEpochMilli(millis);
    }

    private static LocalDateTime wallTime(JsonNode node) {
      // Garmin encodes the wall-clock components as epoch milliseconds on a UTC timeline.
      Instant encoded = instant(node);
      return encoded == null ? null : LocalDateTime.ofInstant(encoded, ZoneOffset.UTC);
    }
  }
}
