package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload.Score;
import com.garmin.analytics.chat.model.sleep.SleepByDateResult;
import com.garmin.analytics.chat.model.sleep.SleepNapsResult;
import com.garmin.analytics.chat.model.sleep.SleepRecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult.Scores;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult.Stages;
import com.garmin.analytics.chat.model.sleep.SleepStressResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult.Statistics;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.stereotype.Service;

@Service
public class SleepAnalyticsService {

  private final SleepAnalyticsRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;

  SleepAnalyticsService(SleepAnalyticsRepository repository, GarminChatProperties properties,
      Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  public SleepByDateResult getSleepByDate(LocalDate date) {
    var payload = load(new DateRange(date, date)).days().get(date);
    if (payload == null) {
      return new SleepByDateResult(date, false, null, null, null, null, null, null, null);
    }
    return new SleepByDateResult(date, true, payload.sleepTimeSeconds(), scores(payload),
        stages(payload), schedule(payload), payload.avgSleepStress(), respiration(payload),
        payload.napTimeSeconds());
  }

  public SleepSummaryResult getSleepSummary(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepSummaryResult(startDate, endDate, period.coverage(),
        statistics(period.days().values(), GarminSleepPayload::sleepTimeSeconds),
        statistics(period.days().values(), payload -> payload.sleepScores() == null
            ? null : points(payload.sleepScores().overall())));
  }

  public SleepScoresResult getSleepScores(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepScoresResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepScoresResult.Day(
            date, payload != null, scores(payload))));
  }

  public SleepStagesResult getSleepStages(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepStagesResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepStagesResult.Day(
            date, payload != null, stages(payload))));
  }

  public SleepScheduleResult getSleepSchedule(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepScheduleResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepScheduleResult.Day(
            date, payload != null, schedule(payload))));
  }

  public SleepStressResult getSleepStress(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepStressResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepStressResult.Day(
            date, payload != null, payload == null ? null : payload.avgSleepStress())));
  }

  public SleepRespirationResult getSleepRespiration(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepRespirationResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepRespirationResult.Day(
            date, payload != null, respiration(payload))));
  }

  public SleepNapsResult getSleepNaps(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    return new SleepNapsResult(startDate, endDate, period.coverage(),
        period.mapDays((date, payload) -> new SleepNapsResult.Day(
            date, payload != null, payload == null ? null : payload.napTimeSeconds())));
  }

  private Period load(DateRange range) {
    validateRange(range);
    return new Period(range,
        repository.findByPeriod(properties.profileId(), range.startDate(), range.endDate()));
  }

  private void validateRange(DateRange range) {
    LocalDate today = LocalDate.now(clock.withZone(properties.timezone()));
    if (range.startDate() == null || range.endDate() == null
        || range.startDate().getYear() < 1 || range.endDate().getYear() > 9999
        || range.endDate().isBefore(range.startDate()) || range.endDate().isAfter(today)) {
      throw new InvalidAnalyticsRequest("Provide valid, ordered sleep dates no later than today.");
    }
    if (range.inclusiveDays() > properties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Choose at most " + properties.maxQueryDays()
          + " calendar days (inclusive).");
    }
  }

  private static Statistics statistics(Collection<GarminSleepPayload> days,
      Function<GarminSleepPayload, Long> measure) {
    int count = 0;
    long min = Long.MAX_VALUE;
    long max = Long.MIN_VALUE;
    var total = BigDecimal.ZERO;
    for (var payload : days) {
      Long value = measure.apply(payload);
      if (value != null) {
        count++;
        min = Math.min(min, value);
        max = Math.max(max, value);
        total = total.add(BigDecimal.valueOf(value));
      }
    }
    if (count == 0) {
      return new Statistics(null, null, null, 0);
    }
    return new Statistics(total.divide(BigDecimal.valueOf(count), MathContext.DECIMAL128),
        min, max, count);
  }

  private static Scores scores(GarminSleepPayload payload) {
    if (payload == null || payload.sleepScores() == null) {
      return null;
    }
    var scores = payload.sleepScores();
    return new Scores(points(scores.overall()), qualifier(scores.overall()),
        points(scores.deepPercentage()), qualifier(scores.deepPercentage()),
        points(scores.lightPercentage()), qualifier(scores.lightPercentage()),
        points(scores.remPercentage()), qualifier(scores.remPercentage()),
        qualifier(scores.totalDuration()), qualifier(scores.stress()),
        qualifier(scores.awakeCount()), qualifier(scores.restlessness()));
  }

  private static Long points(Score score) {
    return score == null ? null : score.value();
  }

  private static String qualifier(Score score) {
    return score == null ? null : score.qualifierKey();
  }

  private static Stages stages(GarminSleepPayload payload) {
    return payload == null ? null : new Stages(payload.deepSleepSeconds(),
        payload.lightSleepSeconds(), payload.remSleepSeconds(), payload.awakeSleepSeconds(),
        payload.unmeasurableSleepSeconds());
  }

  private static Schedule schedule(GarminSleepPayload payload) {
    return payload == null ? null : new Schedule(utc(payload.sleepStartTimestampGMT()),
        utc(payload.sleepEndTimestampGMT()), wallTime(payload.sleepStartTimestampLocal()),
        wallTime(payload.sleepEndTimestampLocal()));
  }

  private static Instant utc(Long millis) {
    return millis == null ? null : Instant.ofEpochMilli(millis);
  }

  private static LocalDateTime wallTime(Long millis) {
    // Garmin encodes the wall-clock components as epoch milliseconds on a UTC timeline.
    return millis == null ? null : LocalDateTime.ofInstant(Instant.ofEpochMilli(millis),
        ZoneOffset.UTC);
  }

  private static Respiration respiration(GarminSleepPayload payload) {
    return payload == null ? null : new Respiration(payload.averageRespirationValue(),
        payload.lowestRespirationValue(), payload.highestRespirationValue());
  }

  private record Period(DateRange range, Map<LocalDate, GarminSleepPayload> days) {

    SleepRecordCoverage coverage() {
      int expectedDays = Math.toIntExact(range.inclusiveDays());
      return new SleepRecordCoverage(expectedDays, days.size(), expectedDays - days.size());
    }

    <T> List<T> mapDays(BiFunction<LocalDate, GarminSleepPayload, T> day) {
      return range.startDate().datesUntil(range.endDate().plusDays(1))
          .map(date -> day.apply(date, days.get(date)))
          .toList();
    }
  }
}
