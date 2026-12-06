package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.MISSING_PROPERTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.SleepRecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult.Statistics;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;

class SleepAnalyticsServiceTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);

  private final SleepAnalyticsRepository repository = mock(SleepAnalyticsRepository.class);
  private static final long PROFILE = ChatTestSupport.PROPERTIES.profileId();

  private final SleepPayloadMapper mapper = new SleepPayloadMapper(ChatTestSupport.JSON);
  private final SleepAnalyticsService service = new SleepAnalyticsService(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK, mapper);

  @Test
  void readsStagedFieldsAndKeepsGarminAttributionAndWallClockTimes() {
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(List.of(row(0, """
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

    var day = service.getSleepByDate(DATE);
    assertThat(day.calendarDate()).isEqualTo(DATE);
    assertThat(day.sourceTable()).isEqualTo("staging.stg_garmin_sleep");
    assertThat(day.source().garminSleepId()).isEqualTo(100L);
    assertThat(day.source().garminCalendarDate()).isEqualTo(DATE);
    assertThat(day.source().sleepFromDevice()).isEqualTo(false);
    var detail = day;
    assertThat(detail.sleepDurationSeconds()).isEqualTo(27000L);
    assertThat(detail.scores().overallScorePoints()).isEqualTo(80L);
    assertThat(detail.scores().overallQualifier()).isEqualTo("GOOD");
    assertThat(detail.scores().deepPercentage()).isEqualTo(13L);
    assertThat(detail.scores().lightPercentage()).isEqualTo(67L);
    assertThat(detail.scores().remPercentage()).isEqualTo(20L);
    assertThat(detail.scores().totalDurationQualifier()).isEqualTo("GOOD");
    assertThat(detail.scores().stressQualifier()).isEqualTo("FAIR");
    assertThat(detail.scores().awakeCountQualifier()).isEqualTo("GOOD");
    assertThat(detail.scores().restlessnessQualifier()).isEqualTo("FAIR");
    assertThat(detail.stages().deepSeconds()).isEqualTo(3600L);
    assertThat(detail.stages().lightSeconds()).isEqualTo(18000L);
    assertThat(detail.stages().remSeconds()).isEqualTo(5400L);
    assertThat(detail.stages().awakeSeconds()).isEqualTo(0L);
    assertThat(detail.stages().unmeasurableSeconds()).isEqualTo(120L);
    assertThat(detail.schedule().sleepStartUtc())
        .isEqualTo(Instant.parse("2026-11-08T20:00:00Z"));
    assertThat(detail.schedule().sleepEndUtc())
        .isEqualTo(Instant.parse("2026-11-09T03:30:00Z"));
    assertThat(detail.schedule().sleepStartLocal())
        .isEqualTo(LocalDateTime.parse("2026-11-08T22:00:00"));
    assertThat(detail.schedule().sleepEndLocal())
        .isEqualTo(LocalDateTime.parse("2026-11-09T05:30:00"));
    assertThat(detail.averageSleepStress()).isEqualTo(new BigDecimal("16.125"));
    assertThat(detail.respiration().averageBreathsPerMinute())
        .isEqualTo(new BigDecimal("13.25"));
    assertThat(detail.respiration().lowestBreathsPerMinute())
        .isEqualTo(new BigDecimal("10.5"));
    assertThat(detail.respiration().highestBreathsPerMinute())
        .isEqualTo(new BigDecimal("16.75"));
    assertThat(detail.totalNapSeconds()).isEqualTo(0L);

    assertThat(service.getSleepScores(DATE, DATE).days().getFirst().scores())
        .isEqualTo(detail.scores());
    assertThat(service.getSleepStages(DATE, DATE).days().getFirst().stages())
        .isEqualTo(detail.stages());
    assertThat(service.getSleepSchedule(DATE, DATE).days().getFirst().schedule())
        .isEqualTo(detail.schedule());
    assertThat(service.getSleepStress(DATE, DATE).days().getFirst().averageSleepStress())
        .isEqualTo(detail.averageSleepStress());
    assertThat(service.getSleepRespiration(DATE, DATE).days().getFirst().respiration())
        .isEqualTo(detail.respiration());
    assertThat(service.getSleepNaps(DATE, DATE).days().getFirst().totalNapSeconds())
        .isEqualTo(detail.totalNapSeconds());
  }

  @Test
  void summarySeparatesMissingAndInvalidReadingsAndIncludesZeroInTheAverage() {
    var range = new DateRange(DATE, DATE.plusDays(5));
    when(repository.findByPeriod(PROFILE, range.startDate(), range.endDate())).thenReturn(List.of(
        row(5, "{\"sleepTimeSeconds\": 27001, \"sleepScores\": {\"overall\": {\"value\": 81}}}"),
        row(4, "{\"sleepTimeSeconds\": 0, \"sleepScores\": {\"overall\": {\"value\": 0}}}"),
        row(3, """
            {"sleepTimeSeconds": "27000", "sleepScores": {"overall": {"value": 101}}}
            """),
        row(2, "{\"sleepTimeSeconds\": null, \"sleepScores\": null}"),
        row(1, "{\"calendarDate\": null, \"sleepScores\": {\"overall\": {\"value\": null}}}")));

    var summary = service.getSleepSummary(range.startDate(), range.endDate());
    assertThat(summary.startDate()).isEqualTo(range.startDate());
    assertThat(summary.endDate()).isEqualTo(range.endDate());
    assertThat(summary.coverage()).isEqualTo(new SleepRecordCoverage(6, 5, 1));
    assertThat(summary.sleepDurationSeconds().average()).isEqualByComparingTo("13500.5");
    assertThat(summary.sleepDurationSeconds().minimum()).isZero();
    assertThat(summary.sleepDurationSeconds().maximum()).isEqualTo(27001L);
    assertThat(summary.overallScorePoints().average()).isEqualByComparingTo("40.5");
    assertThat(summary.overallScorePoints().minimum()).isZero();
    assertThat(summary.overallScorePoints().maximum()).isEqualTo(81L);

    assertCoverage(summary.coverage(), summary.sleepDurationSeconds(), 2, 1, 1, 1, 1);
    assertCoverage(summary.coverage(), summary.overallScorePoints(), 2, 0, 2, 1, 1);
  }

  @Test
  void preservesUnavailableValuesWithoutFallingBackToOtherMeasurements() {
    var range = new DateRange(DATE, DATE.plusDays(1));
    var partial = row(0, """
        {
          "calendarDate": null,
          "sleepScores": {"overall": [], "deepPercentage": {"value": null}, "stress": null},
          "sleepTimeSeconds": 9223372036854775808,
          "deepSleepSeconds": -60, "lightSleepSeconds": 30.5, "awakeSleepSeconds": 0,
          "sleepStartTimestampGMT": 0,
          "averageRespirationValue": true, "lowestRespirationValue": null,
          "napTimeSeconds": null
        }
        """);
    when(repository.findByPeriod(PROFILE, range.startDate(), range.endDate()))
        .thenReturn(List.of(partial));
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(List.of(partial));

    var sleep = service.getSleepByDate(DATE);
    assertThat(sleep.sleepDurationSeconds()).isNull();
    assertThat(sleep.stages().awakeSeconds()).isZero();
    assertThat(sleep.schedule().sleepStartUtc()).isEqualTo(Instant.EPOCH);
    assertThat(sleep.schedule().sleepStartLocal()).isNull();
    assertThat(sleep.unavailableFields())
        .containsEntry("sleepDurationSeconds", INVALID_VALUE)
        .containsEntry("scores.overallScorePoints", INVALID_VALUE)
        .containsEntry("scores.deepPercentage", JSON_NULL)
        .containsEntry("scores.stressQualifier", JSON_NULL)
        .containsEntry("scores.totalDurationQualifier", MISSING_PROPERTY)
        .containsEntry("stages.deepSeconds", INVALID_VALUE)
        .containsEntry("stages.lightSeconds", INVALID_VALUE)
        .containsEntry("schedule.sleepStartLocal", MISSING_PROPERTY)
        .containsEntry("respiration.averageBreathsPerMinute", INVALID_VALUE)
        .containsEntry("respiration.lowestBreathsPerMinute", JSON_NULL)
        .containsEntry("respiration.highestBreathsPerMinute", MISSING_PROPERTY)
        .doesNotContainKeys("stages.awakeSeconds", "schedule.sleepStartUtc");

    var naps = service.getSleepNaps(range.startDate(), range.endDate());
    assertThat(naps.coverage()).isEqualTo(new SleepRecordCoverage(2, 1, 1));
    assertThat(naps.days()).extracting(day -> day.calendarDate())
        .containsExactly(DATE, DATE.plusDays(1));
    assertThat(naps.days().getFirst().source()).isNotNull();
    assertThat(naps.days().getFirst().totalNapSeconds()).isNull();
    assertThat(naps.days().getFirst().source().garminCalendarDate()).isNull();
    assertThat(naps.days().getFirst().unavailableFields())
        .containsEntry("totalNapSeconds", JSON_NULL)
        .containsEntry("source.garminCalendarDate", JSON_NULL);
    assertThat(naps.days().getLast().source()).isNull();
    assertThat(naps.days().getLast().totalNapSeconds()).isNull();
    assertThat(naps.days().getLast().unavailableFields()).isEmpty();
    var summary = service.getSleepSummary(range.startDate(), range.endDate());
    assertThat(summary.sleepDurationSeconds().average()).isNull();
    assertThat(summary.sleepDurationSeconds().minimum()).isNull();
    assertThat(summary.sleepDurationSeconds().maximum()).isNull();
    assertThat(summary.overallScorePoints().average()).isNull();
  }

  @Test
  void rejectsInvalidAndOversizeDatesBeforeQuerying() {
    var today = LocalDate.of(2026, 11, 16);
    assertThatThrownBy(() -> service.getSleepByDate(null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getSleepSummary(null, DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    for (var range : List.of(new DateRange(DATE, null), new DateRange(DATE, DATE.minusDays(1)),
        new DateRange(today, today.plusDays(1)), new DateRange(LocalDate.MIN, DATE),
        new DateRange(today.minusDays(31), today))) {
      assertThatThrownBy(() -> service.getSleepStages(range.startDate(), range.endDate()))
          .isInstanceOf(InvalidAnalyticsRequest.class);
    }
    verifyNoInteractions(repository);
  }

  @Test
  void acceptsTheInclusiveLimitAndUsesTheConfiguredTimezoneForToday() {
    var clock = Clock.fixed(Instant.parse("2026-11-15T23:30:00Z"), ZoneOffset.UTC);
    var inOslo = new SleepAnalyticsService(repository, ChatTestSupport.PROPERTIES, clock, mapper);
    var today = LocalDate.of(2026, 11, 16);
    var range = new DateRange(today.minusDays(30), today);
    when(repository.findByPeriod(PROFILE, range.startDate(), range.endDate()))
        .thenReturn(List.of());

    assertThat(inOslo.getSleepScores(range.startDate(), range.endDate()).coverage())
        .isEqualTo(new SleepRecordCoverage(31, 0, 31));
    var summary = inOslo.getSleepSummary(range.startDate(), range.endDate());
    assertCoverage(summary.coverage(), summary.sleepDurationSeconds(), 0, 0, 0, 0, 0);
    assertThat(summary.sleepDurationSeconds().average()).isNull();
  }

  @Test
  void propagatesSpringDatabaseAndTimeoutFailuresUnchanged() {
    var databaseFailure = new DataAccessResourceFailureException("database unavailable");
    var timeout = new QueryTimeoutException("query timed out");
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenThrow(databaseFailure, timeout);

    assertThatThrownBy(() -> service.getSleepByDate(DATE)).isSameAs(databaseFailure);
    assertThatThrownBy(() -> service.getSleepByDate(DATE)).isSameAs(timeout);
  }

  private static void assertCoverage(SleepRecordCoverage records, Statistics metric,
      int available, int missingProperty, int jsonNull, int invalid, int zero) {
    assertThat(records.expectedDays())
        .isEqualTo(records.recordedDays() + records.missingRecordDays());
    assertThat(metric.availableDays()).isEqualTo(available);
    assertThat(metric.missingPropertyDays()).isEqualTo(missingProperty);
    assertThat(metric.jsonNullDays()).isEqualTo(jsonNull);
    assertThat(metric.invalidValueDays()).isEqualTo(invalid);
    assertThat(metric.zeroDays()).isEqualTo(zero).isLessThanOrEqualTo(metric.availableDays());
    assertThat(records.recordedDays()).isEqualTo(metric.availableDays()
        + metric.missingPropertyDays() + metric.jsonNullDays() + metric.invalidValueDays());
  }

  private static SleepRow row(int offset, String json) {
    return new SleepRow(DATE.plusDays(offset), json);
  }

  private static long epochMillis(String utc) {
    return Instant.parse(utc).toEpochMilli();
  }
}
