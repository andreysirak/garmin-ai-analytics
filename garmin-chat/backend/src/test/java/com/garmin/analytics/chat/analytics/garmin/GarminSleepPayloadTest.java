package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.MISSING_PROPERTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;

class GarminSleepPayloadTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private final SleepAnalyticsService service = new SleepAnalyticsService(
      mock(SleepAnalyticsRepository.class), ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK,
      ChatTestSupport.JSON);

  @Test
  void discardsOutOfRangeTimestampsAndKeepsValidZeroAndBoundaryReadings() {
    var reading = read("""
        {
          "sleepStartTimestampGMT": -62135596800001,
          "sleepEndTimestampGMT": 9223372036854775808,
          "sleepStartTimestampLocal": 253402300800000,
          "sleepEndTimestampLocal": 9223372036854775807
        }
        """);
    var schedule = reading.schedule();
    assertThat(schedule.sleepStartUtc()).isNull();
    assertThat(schedule.sleepEndUtc()).isNull();
    assertThat(schedule.sleepStartLocal()).isNull();
    assertThat(schedule.sleepEndLocal()).isNull();
    assertThat(reading.issues())
        .containsOnlyKeys("schedule.sleepStartUtc", "schedule.sleepEndUtc",
            "schedule.sleepStartLocal", "schedule.sleepEndLocal");
    assertThat(reading.issues().values()).containsOnly(INVALID_VALUE);

    var valid = read("""
        {
          "sleepStartTimestampGMT": -62135596800000,
          "sleepEndTimestampGMT": 253402300799999,
          "sleepStartTimestampLocal": 0,
          "sleepEndTimestampLocal": 253402300799999
        }
        """);
    var validSchedule = valid.schedule();
    assertThat(validSchedule.sleepStartUtc()).isEqualTo(Instant.parse("0001-01-01T00:00:00Z"));
    assertThat(validSchedule.sleepEndUtc()).isEqualTo(Instant.parse("9999-12-31T23:59:59.999Z"));
    assertThat(validSchedule.sleepStartLocal())
        .isEqualTo(LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
    assertThat(validSchedule.sleepEndLocal())
        .isEqualTo(LocalDateTime.parse("9999-12-31T23:59:59.999"));
    assertThat(valid.issues()).isEmpty();
  }

  @Test
  void preservesExactDecimalsAndRecordsOnlyIssuesForRequestedFields() {
    var reading = read("""
        {"calendarDate":"2026-02-30","napTimeSeconds":null,"awakeSleepSeconds":0,
         "avgSleepStress":1.234567890123456789}
        """);

    assertThat(reading.averageSleepStress()).isEqualByComparingTo("1.234567890123456789");
    assertThat(reading.issues()).isEmpty();
    assertThat(reading.totalNapSeconds()).isNull();
    assertThat(reading.stages().awakeSeconds()).isZero();
    assertThat(reading.source().garminCalendarDate()).isNull();
    assertThat(reading.issues())
        .containsEntry("totalNapSeconds", JSON_NULL)
        .containsEntry("stages.deepSeconds", MISSING_PROPERTY)
        .containsEntry("source.garminCalendarDate", INVALID_VALUE)
        .doesNotContainKeys("averageSleepStress", "stages.awakeSeconds");
  }

  @Test
  void missingRowDoesNotCreateFieldIssues() {
    var reading = new SleepMeasurements(null);
    assertThat(reading.source()).isNull();
    assertThat(reading.totalNapSeconds()).isNull();
    assertThat(reading.scores()).isNull();
    assertThat(reading.issues()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"2026-11-09T10:00:00Z", " 2026-11-09 "})
  void calendarDateRequiresTheGarminDateFormat(String date) {
    var reading = read("""
        {"calendarDate":"%s"}
        """.formatted(date));
    assertThat(reading.source().garminCalendarDate()).isNull();
    assertThat(reading.issues()).containsEntry("source.garminCalendarDate", INVALID_VALUE);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"null", "[]", "17"})
  void explainsAbsentOrNonObjectProjection(String payload) {
    assertThatThrownBy(() -> read(payload))
        .isInstanceOf(MalformedSleepDataException.class)
        .hasMessageContaining(DATE.toString())
        .hasMessageContaining(payload == null ? "projection is absent" : "Expected a JSON object")
        .hasNoCause();
  }

  @ParameterizedTest
  @ValueSource(strings = {"{", "{} []"})
  void explainsUnreadableProjectionAndRetainsParserCause(String payload) {
    assertThatThrownBy(() -> read(payload))
        .isInstanceOf(MalformedSleepDataException.class)
        .hasMessageContaining(DATE.toString())
        .hasMessageContaining("projection is unreadable")
        .hasCauseInstanceOf(JacksonException.class);
  }

  @Test
  void bindsNestedScoresAndIgnoresUnmodeledPayloadFields() {
    var payload = decode("""
        {
          "sleepTimeSeconds": 0,
          "sleepScores": {
            "overall": {"value": 82, "qualifierKey": "GOOD", "extra": true},
            "deepPercentage": {"value": "15"},
            "lightPercentage": {"value": null},
            "remPercentage": [],
            "unknownComponent": {"value": 50}
          },
          "unrelated": {"history": [1, 2, 3]}
        }
        """);
    var scores = payload.sleepScores().value();
    assertThat(payload.sleepTimeSeconds().value()).isZero();
    var overall = scores.overall().value();
    assertThat(overall.value().value()).isEqualTo(82L);
    assertThat(overall.qualifierKey().value()).isEqualTo("GOOD");
    assertThat(scores.deepPercentage().value().value().issue()).isEqualTo(INVALID_VALUE);
    assertThat(scores.lightPercentage().value().value().issue()).isEqualTo(JSON_NULL);
    assertThat(scores.remPercentage().issue()).isEqualTo(INVALID_VALUE);
    assertThat(scores.awakeCount().issue()).isEqualTo(MISSING_PROPERTY);
  }

  private SleepMeasurements read(String payload) {
    return new SleepMeasurements(decode(payload));
  }

  private GarminSleepPayload decode(String payload) {
    return service.decodePayload(new SleepRow(DATE, payload));
  }
}
