package com.garmin.analytics.chat.analytics.garmin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.SleepRecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult.Statistics;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;

class SleepAnalyticsServiceTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);

  private static final long PROFILE = ChatTestSupport.PROPERTIES.profileId();

  private final SleepAnalyticsRepository repository = mock(SleepAnalyticsRepository.class);

  private final SleepAnalyticsService service = new SleepAnalyticsService(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK);

  @Test
  void readsStagedFieldsAndKeepsGarminAttributionAndWallClockTimes() {
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(Map.of(DATE, payload("""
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
    assertThat(day.recorded()).isTrue();
    assertThat(day.sleepDurationSeconds()).isEqualTo(27000L);
    assertThat(day.scores().overallScorePoints()).isEqualTo(80L);
    assertThat(day.scores().overallQualifier()).isEqualTo("GOOD");
    assertThat(day.scores().deepPercentage()).isEqualTo(13L);
    assertThat(day.scores().lightPercentage()).isEqualTo(67L);
    assertThat(day.scores().remPercentage()).isEqualTo(20L);
    assertThat(day.scores().totalDurationQualifier()).isEqualTo("GOOD");
    assertThat(day.scores().stressQualifier()).isEqualTo("FAIR");
    assertThat(day.scores().awakeCountQualifier()).isEqualTo("GOOD");
    assertThat(day.scores().restlessnessQualifier()).isEqualTo("FAIR");
    assertThat(day.stages().deepSeconds()).isEqualTo(3600L);
    assertThat(day.stages().lightSeconds()).isEqualTo(18000L);
    assertThat(day.stages().remSeconds()).isEqualTo(5400L);
    assertThat(day.stages().awakeSeconds()).isEqualTo(0L);
    assertThat(day.stages().unmeasurableSeconds()).isEqualTo(120L);
    assertThat(day.schedule().sleepStartUtc())
        .isEqualTo(Instant.parse("2026-11-08T20:00:00Z"));
    assertThat(day.schedule().sleepEndUtc())
        .isEqualTo(Instant.parse("2026-11-09T03:30:00Z"));
    assertThat(day.schedule().sleepStartLocal())
        .isEqualTo(LocalDateTime.parse("2026-11-08T22:00:00"));
    assertThat(day.schedule().sleepEndLocal())
        .isEqualTo(LocalDateTime.parse("2026-11-09T05:30:00"));
    assertThat(day.averageSleepStress()).isEqualTo(new BigDecimal("16.125"));
    assertThat(day.respiration().averageBreathsPerMinute())
        .isEqualTo(new BigDecimal("13.25"));
    assertThat(day.respiration().lowestBreathsPerMinute())
        .isEqualTo(new BigDecimal("10.5"));
    assertThat(day.respiration().highestBreathsPerMinute())
        .isEqualTo(new BigDecimal("16.75"));
    assertThat(day.totalNapSeconds()).isEqualTo(0L);

    assertThat(service.getSleepScores(DATE, DATE).days().getFirst().scores())
        .isEqualTo(day.scores());
    assertThat(service.getSleepStages(DATE, DATE).days().getFirst().stages())
        .isEqualTo(day.stages());
    assertThat(service.getSleepSchedule(DATE, DATE).days().getFirst().schedule())
        .isEqualTo(day.schedule());
    assertThat(service.getSleepStress(DATE, DATE).days().getFirst().averageSleepStress())
        .isEqualTo(day.averageSleepStress());
    assertThat(service.getSleepRespiration(DATE, DATE).days().getFirst().respiration())
        .isEqualTo(day.respiration());
    assertThat(service.getSleepNaps(DATE, DATE).days().getFirst().totalNapSeconds())
        .isEqualTo(day.totalNapSeconds());
  }

  @Test
  void summaryExcludesMissingMeasurementsAndIncludesZeroInTheAverage() {
    var end = DATE.plusDays(5);
    when(repository.findByPeriod(PROFILE, DATE, end)).thenReturn(Map.of(
        DATE.plusDays(5), payload("""
            {"sleepTimeSeconds":27001,"sleepScores":{"overall":{"value":81}}}
            """),
        DATE.plusDays(4), payload("""
            {"sleepTimeSeconds":0,"sleepScores":{"overall":{"value":0}}}
            """),
        DATE.plusDays(3), payload("""
            {"sleepScores":{"overall":{"value":60}}}
            """),
        DATE.plusDays(2), payload("""
            {"sleepTimeSeconds":null,"sleepScores":null}
            """),
        DATE.plusDays(1), payload("{}")));

    var summary = service.getSleepSummary(DATE, end);
    assertThat(summary.startDate()).isEqualTo(DATE);
    assertThat(summary.endDate()).isEqualTo(end);
    assertThat(summary.coverage()).isEqualTo(new SleepRecordCoverage(6, 5, 1));
    assertThat(summary.sleepDurationSeconds().average()).isEqualByComparingTo("13500.5");
    assertThat(summary.sleepDurationSeconds().minimum()).isZero();
    assertThat(summary.sleepDurationSeconds().maximum()).isEqualTo(27001L);
    assertThat(summary.overallScorePoints().average()).isEqualByComparingTo("47");
    assertThat(summary.overallScorePoints().minimum()).isZero();
    assertThat(summary.overallScorePoints().maximum()).isEqualTo(81L);
    assertThat(summary.sleepDurationSeconds().availableDays()).isEqualTo(2);
    assertThat(summary.overallScorePoints().availableDays()).isEqualTo(3);
  }

  @Test
  void preservesNullAndZeroAndDistinguishesRecordedDaysFromMissingDays() {
    var end = DATE.plusDays(1);
    var partial = payload("""
        {
          "sleepScores": {"deepPercentage":{"value":null}},
          "awakeSleepSeconds":0,
          "sleepStartTimestampGMT":0,
          "sleepEndTimestampLocal":3600000,
          "lowestRespirationValue":null,
          "napTimeSeconds":null
        }
        """);
    when(repository.findByPeriod(PROFILE, DATE, end)).thenReturn(Map.of(DATE, partial));
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(Map.of(DATE, partial));

    var sleep = service.getSleepByDate(DATE);
    assertThat(sleep.recorded()).isTrue();
    assertThat(sleep.sleepDurationSeconds()).isNull();
    assertThat(sleep.scores().overallScorePoints()).isNull();
    assertThat(sleep.scores().deepPercentage()).isNull();
    assertThat(sleep.stages().deepSeconds()).isNull();
    assertThat(sleep.stages().awakeSeconds()).isZero();
    assertThat(sleep.schedule().sleepStartUtc()).isEqualTo(Instant.EPOCH);
    assertThat(sleep.schedule().sleepStartLocal()).isNull();
    assertThat(sleep.schedule().sleepEndLocal()).isEqualTo(
        LocalDateTime.parse("1970-01-01T01:00:00"));
    assertThat(sleep.respiration().lowestBreathsPerMinute()).isNull();

    var naps = service.getSleepNaps(DATE, end);
    assertThat(naps.coverage()).isEqualTo(new SleepRecordCoverage(2, 1, 1));
    assertThat(naps.days()).extracting(day -> day.calendarDate()).containsExactly(DATE, end);
    assertThat(naps.days().getFirst().recorded()).isTrue();
    assertThat(naps.days().getFirst().totalNapSeconds()).isNull();
    assertThat(naps.days().getLast().recorded()).isFalse();
    assertThat(naps.days().getLast().totalNapSeconds()).isNull();

    var summary = service.getSleepSummary(DATE, end);
    assertThat(summary.sleepDurationSeconds()).isEqualTo(new Statistics(null, null, null, 0));
    assertThat(summary.overallScorePoints()).isEqualTo(new Statistics(null, null, null, 0));
  }

  @Test
  void missingSingleDayIsExplicitAndHasNoMeasurements() {
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(Map.of());
    var day = service.getSleepByDate(DATE);
    assertThat(day.calendarDate()).isEqualTo(DATE);
    assertThat(day.recorded()).isFalse();
    assertThat(day.sleepDurationSeconds()).isNull();
    assertThat(day.stages()).isNull();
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
    var inOslo = new SleepAnalyticsService(repository, ChatTestSupport.PROPERTIES, clock);
    var today = LocalDate.of(2026, 11, 16);
    var range = new DateRange(today.minusDays(30), today);
    when(repository.findByPeriod(PROFILE, range.startDate(), range.endDate()))
        .thenReturn(Map.of());

    assertThat(inOslo.getSleepScores(range.startDate(), range.endDate()).coverage())
        .isEqualTo(new SleepRecordCoverage(31, 0, 31));
    var summary = inOslo.getSleepSummary(range.startDate(), range.endDate());
    assertThat(summary.coverage()).isEqualTo(new SleepRecordCoverage(31, 0, 31));
    assertThat(summary.sleepDurationSeconds()).isEqualTo(new Statistics(null, null, null, 0));
  }

  @Test
  void propagatesSpringDatabaseAndTimeoutFailuresUnchanged() {
    var databaseFailure = new DataAccessResourceFailureException("database unavailable");
    var timeout = new QueryTimeoutException("query timed out");
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenThrow(databaseFailure, timeout);

    assertThatThrownBy(() -> service.getSleepByDate(DATE)).isSameAs(databaseFailure);
    assertThatThrownBy(() -> service.getSleepByDate(DATE)).isSameAs(timeout);
  }

  private static GarminSleepPayload payload(String json) {
    return ChatTestSupport.JSON.readValue(json, GarminSleepPayload.class);
  }

  private static long epochMillis(String utc) {
    return Instant.parse(utc).toEpochMilli();
  }
}
