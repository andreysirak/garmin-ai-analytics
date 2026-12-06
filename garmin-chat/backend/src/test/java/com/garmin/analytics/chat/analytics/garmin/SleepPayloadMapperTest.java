package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.MISSING_PROPERTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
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

class SleepPayloadMapperTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private final SleepPayloadMapper mapper = new SleepPayloadMapper(ChatTestSupport.JSON);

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
    var reading = mapper.read(null);
    assertThat(reading.source()).isNull();
    assertThat(reading.totalNapSeconds()).isNull();
    assertThat(reading.scores()).isNull();
    assertThat(reading.issues()).isEmpty();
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

  private SleepPayloadMapper.Readings read(String payload) {
    return mapper.read(new SleepRow(DATE, payload));
  }
}
