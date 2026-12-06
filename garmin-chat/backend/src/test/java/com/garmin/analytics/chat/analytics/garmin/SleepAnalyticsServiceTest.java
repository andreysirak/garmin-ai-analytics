package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepResults.Availability.AVAILABLE;
import static com.garmin.analytics.chat.model.sleep.SleepResults.Availability.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepResults.Availability.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepResults.Availability.MISSING_PROPERTY;
import static com.garmin.analytics.chat.model.sleep.SleepResults.Availability.MISSING_RECORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.SleepResults.Observation;
import com.garmin.analytics.chat.model.sleep.SleepResults.ObservationCoverage;
import com.garmin.analytics.chat.model.sleep.SleepResults.RecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepDay;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class SleepAnalyticsServiceTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);

  private final SleepAnalyticsRepository repository = mock(SleepAnalyticsRepository.class);
  private final GarminSleepTools tools = new GarminSleepTools(new SleepAnalyticsService(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK));

  @Test
  void readsStagedFieldsAndKeepsGarminAttributionAndWallClockTimes() {
    var range = new DateRange(DATE, DATE);
    when(repository.findSleep(range)).thenReturn(List.of(row(0, """
        {
          "id": 100, "calendarDate": "2026-11-09", "sleepFromDevice": false,
          "sleepTimeSeconds": 27000,
          "deepSleepSeconds": 3600, "lightSleepSeconds": 18000, "remSleepSeconds": 5400,
          "awakeSleepSeconds": 0, "unmeasurableSleepSeconds": 120,
          "sleepScores": {
            "overall": {"value": 80, "qualifierKey": "GOOD"},
            "deepPercentage": {"value": 13, "qualifierKey": "FAIR"},
            "lightPercentage": {"value": 67, "qualifierKey": "GOOD"},
            "remPercentage": {"value": 20, "qualifierKey": "GOOD"},
            "totalDuration": {"qualifierKey": "GOOD", "optimalStart": 28800.0},
            "stress": {"qualifierKey": "FAIR"},
            "awakeCount": {"qualifierKey": "GOOD"},
            "restlessness": {"qualifierKey": "FAIR"}
          },
          "sleepStartTimestampGMT": %d, "sleepEndTimestampGMT": %d,
          "sleepStartTimestampLocal": %d, "sleepEndTimestampLocal": %d,
          "avgSleepStress": 16.125,
          "averageRespirationValue": 13.25, "lowestRespirationValue": 10.5,
          "highestRespirationValue": 16.75,
          "napTimeSeconds": 0
        }
        """.formatted(epochMillis("2026-11-08T20:00:00Z"), epochMillis("2026-11-09T03:30:00Z"),
        epochMillis("2026-11-08T22:00:00Z"), epochMillis("2026-11-09T05:30:00Z")))));

    var day = tools.getSleepByDate(DATE);
    assertThat(day.calendarDate()).isEqualTo(DATE);
    assertThat(day.source().table()).isEqualTo("staging.stg_garmin_sleep");
    assertThat(day.source().garminSleepId()).isEqualTo(available(100L));
    assertThat(day.source().garminCalendarDate()).isEqualTo(available(DATE));
    assertThat(day.source().sleepFromDevice()).isEqualTo(available(false));
    var detail = day.measurements();
    assertThat(detail.sleepDurationSeconds()).isEqualTo(available(27000L));
    assertThat(detail.scores().overallScorePoints().value()).isEqualTo(available(80L));
    assertThat(detail.scores().overallScorePoints().qualifierKey()).isEqualTo(available("GOOD"));
    assertThat(detail.scores().deepPercentage().value()).isEqualTo(available(13L));
    assertThat(detail.scores().lightPercentage().value()).isEqualTo(available(67L));
    assertThat(detail.scores().remPercentage().value()).isEqualTo(available(20L));
    assertThat(detail.scores().totalDurationQualifier()).isEqualTo(available("GOOD"));
    assertThat(detail.scores().stressQualifier()).isEqualTo(available("FAIR"));
    assertThat(detail.scores().awakeCountQualifier()).isEqualTo(available("GOOD"));
    assertThat(detail.scores().restlessnessQualifier()).isEqualTo(available("FAIR"));
    assertThat(detail.stages().deepSeconds()).isEqualTo(available(3600L));
    assertThat(detail.stages().lightSeconds()).isEqualTo(available(18000L));
    assertThat(detail.stages().remSeconds()).isEqualTo(available(5400L));
    assertThat(detail.stages().awakeSeconds()).isEqualTo(available(0L));
    assertThat(detail.stages().unmeasurableSeconds()).isEqualTo(available(120L));
    assertThat(detail.schedule().sleepStartUtc())
        .isEqualTo(available(Instant.parse("2026-11-08T20:00:00Z")));
    assertThat(detail.schedule().sleepEndUtc())
        .isEqualTo(available(Instant.parse("2026-11-09T03:30:00Z")));
    assertThat(detail.schedule().sleepStartLocal())
        .isEqualTo(available(LocalDateTime.parse("2026-11-08T22:00:00")));
    assertThat(detail.schedule().sleepEndLocal())
        .isEqualTo(available(LocalDateTime.parse("2026-11-09T05:30:00")));
    assertThat(detail.stress().averageSleepStress()).isEqualTo(available(new BigDecimal("16.125")));
    assertThat(detail.respiration().averageBreathsPerMinute())
        .isEqualTo(available(new BigDecimal("13.25")));
    assertThat(detail.respiration().lowestBreathsPerMinute())
        .isEqualTo(available(new BigDecimal("10.5")));
    assertThat(detail.respiration().highestBreathsPerMinute())
        .isEqualTo(available(new BigDecimal("16.75")));
    assertThat(detail.naps().totalNapSeconds()).isEqualTo(available(0L));

    assertThat(tools.getSleepScores(range).days().getFirst().measurements())
        .isEqualTo(detail.scores());
    assertThat(tools.getSleepStages(range).days().getFirst().measurements())
        .isEqualTo(detail.stages());
    assertThat(tools.getSleepSchedule(range).days().getFirst().measurements())
        .isEqualTo(detail.schedule());
    assertThat(tools.getSleepStress(range).days().getFirst().measurements())
        .isEqualTo(detail.stress());
    assertThat(tools.getSleepRespiration(range).days().getFirst().measurements())
        .isEqualTo(detail.respiration());
    assertThat(tools.getSleepNaps(range).days().getFirst().measurements()).isEqualTo(detail.naps());
  }

  @Test
  void summarySeparatesMissingAndInvalidReadingsAndIncludesZeroInTheAverage() {
    var range = new DateRange(DATE, DATE.plusDays(5));
    when(repository.findSleep(range)).thenReturn(List.of(
        row(5, "{\"sleepTimeSeconds\": 27001, \"sleepScores\": {\"overall\": {\"value\": 81}}}"),
        row(4, "{\"sleepTimeSeconds\": 0, \"sleepScores\": {\"overall\": {\"value\": 0}}}"),
        row(3, """
            {"sleepTimeSeconds": "27000", "sleepScores": {"overall": {"value": 101}}}
            """),
        row(2, "{\"sleepTimeSeconds\": null, \"sleepScores\": null}"),
        row(1, "{\"calendarDate\": null}")));

    var summary = tools.getSleepSummary(range);
    assertThat(summary.daily().range()).isEqualTo(range);
    assertThat(summary.daily().coverage()).isEqualTo(new RecordCoverage(6, 5, 1));
    assertThat(summary.daily().days()).extracting(SleepDay::calendarDate)
        .containsExactlyElementsOf(DATE.datesUntil(DATE.plusDays(6)).toList());
    assertThat(summary.daily().days().getFirst().source()).isNull();
    assertThat(summary.daily().days().get(1).source().garminCalendarDate().availability())
        .isEqualTo(JSON_NULL);
    assertThat(summary.daily().days().stream()
        .map(day -> day.measurements().sleepDurationSeconds().availability()))
        .containsExactly(MISSING_RECORD, MISSING_PROPERTY, JSON_NULL, INVALID_VALUE,
            AVAILABLE, AVAILABLE);
    assertThat(summary.sleepDurationSeconds().average()).isEqualByComparingTo("13500.5");
    assertThat(summary.sleepDurationSeconds().minimum()).isZero();
    assertThat(summary.sleepDurationSeconds().maximum()).isEqualTo(27001L);
    assertThat(summary.overallScorePoints().average()).isEqualByComparingTo("40.5");
    var coverage = new ObservationCoverage(6, 2, 3, 1, 1, 1, 1, 1);
    assertThat(summary.sleepDurationSeconds().coverage()).isEqualTo(coverage);
    assertThat(summary.overallScorePoints().coverage()).isEqualTo(coverage);
  }

  @Test
  void preservesUnavailableValuesWithoutFallingBackToOtherMeasurements() {
    var range = new DateRange(DATE, DATE.plusDays(1));
    var partial = row(0, """
        {
          "sleepScores": {"overall": [], "deepPercentage": {"value": null}, "stress": null},
          "sleepTimeSeconds": 9223372036854775808,
          "deepSleepSeconds": -60, "lightSleepSeconds": 30.5, "awakeSleepSeconds": 0,
          "sleepStartTimestampGMT": 0,
          "averageRespirationValue": true, "lowestRespirationValue": null,
          "napTimeSeconds": null
        }
        """);
    when(repository.findSleep(range)).thenReturn(List.of(partial));
    when(repository.findSleep(new DateRange(DATE, DATE))).thenReturn(List.of(partial));

    var sleep = tools.getSleepByDate(DATE).measurements();
    assertThat(sleep.sleepDurationSeconds().availability()).isEqualTo(INVALID_VALUE);
    assertThat(sleep.scores().overallScorePoints().value().availability()).isEqualTo(INVALID_VALUE);
    assertThat(sleep.scores().deepPercentage().value().availability()).isEqualTo(JSON_NULL);
    assertThat(sleep.scores().stressQualifier().availability()).isEqualTo(JSON_NULL);
    assertThat(sleep.scores().totalDurationQualifier().availability()).isEqualTo(MISSING_PROPERTY);
    assertThat(sleep.stages().deepSeconds().availability()).isEqualTo(INVALID_VALUE);
    assertThat(sleep.stages().lightSeconds().availability()).isEqualTo(INVALID_VALUE);
    assertThat(sleep.stages().awakeSeconds()).isEqualTo(available(0L));
    assertThat(sleep.schedule().sleepStartUtc()).isEqualTo(available(Instant.EPOCH));
    assertThat(sleep.schedule().sleepStartLocal().availability()).isEqualTo(MISSING_PROPERTY);
    assertThat(sleep.respiration().averageBreathsPerMinute().availability())
        .isEqualTo(INVALID_VALUE);
    assertThat(sleep.respiration().lowestBreathsPerMinute().availability()).isEqualTo(JSON_NULL);
    assertThat(sleep.respiration().highestBreathsPerMinute().availability())
        .isEqualTo(MISSING_PROPERTY);

    var naps = tools.getSleepNaps(range);
    assertThat(naps.days().stream().map(day -> day.measurements().totalNapSeconds().availability()))
        .containsExactly(JSON_NULL, MISSING_RECORD);
    var summary = tools.getSleepSummary(range);
    assertThat(summary.sleepDurationSeconds().average()).isNull();
    assertThat(summary.sleepDurationSeconds().minimum()).isNull();
    assertThat(summary.sleepDurationSeconds().maximum()).isNull();
    assertThat(summary.overallScorePoints().average()).isNull();
  }

  @Test
  void rejectsInvalidAndOversizeDatesBeforeQuerying() {
    var today = LocalDate.of(2026, 11, 16);
    assertThatThrownBy(() -> tools.getSleepByDate(null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> tools.getSleepSummary(null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    for (var range : List.of(new DateRange(DATE, null), new DateRange(DATE, DATE.minusDays(1)),
        new DateRange(today, today.plusDays(1)), new DateRange(LocalDate.MIN, DATE),
        new DateRange(today.minusDays(31), today))) {
      assertThatThrownBy(() -> tools.getSleepStages(range))
          .isInstanceOf(InvalidAnalyticsRequest.class);
    }
    verifyNoInteractions(repository);
  }

  @Test
  void acceptsTheInclusiveLimitAndUsesTheConfiguredTimezoneForToday() {
    var clock = Clock.fixed(Instant.parse("2026-11-15T23:30:00Z"), ZoneOffset.UTC);
    var inOslo = new GarminSleepTools(new SleepAnalyticsService(
        repository, ChatTestSupport.PROPERTIES, clock));
    var today = LocalDate.of(2026, 11, 16);
    var range = new DateRange(today.minusDays(30), today);
    when(repository.findSleep(range)).thenReturn(List.of());

    assertThat(inOslo.getSleepScores(range).coverage()).isEqualTo(new RecordCoverage(31, 0, 31));
  }

  private static SleepRow row(int offset, String json) {
    return new SleepRow(DATE.plusDays(offset), ChatTestSupport.JSON.readTree(json));
  }

  private static <T> Observation<T> available(T value) {
    return new Observation<>(AVAILABLE, value);
  }

  private static long epochMillis(String utc) {
    return Instant.parse(utc).toEpochMilli();
  }
}
