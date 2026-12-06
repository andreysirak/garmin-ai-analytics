package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.analytics.garmin.SleepMeasurements.DURATION;
import static com.garmin.analytics.chat.analytics.garmin.SleepMeasurements.OVERALL_SCORE;
import static com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SOURCE_TABLE;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.SleepByDateResult;
import com.garmin.analytics.chat.model.sleep.SleepFieldIssue;
import com.garmin.analytics.chat.model.sleep.SleepNapsResult;
import com.garmin.analytics.chat.model.sleep.SleepRecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult;
import com.garmin.analytics.chat.model.sleep.SleepStressResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult.Statistics;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Service
public class SleepAnalyticsService {

  private final SleepAnalyticsRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;
  private final ObjectReader payloadReader;

  SleepAnalyticsService(SleepAnalyticsRepository repository, GarminChatProperties properties,
      Clock clock, ObjectMapper mapper) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
    this.payloadReader = mapper.readerFor(GarminSleepPayload.class)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  }

  public SleepByDateResult getSleepByDate(LocalDate date) {
    var period = load(new DateRange(date, date));
    var readings = measurements(period.rows().get(date));
    return new SleepByDateResult(SOURCE_TABLE, date, readings.source(),
        readings.sleepDurationSeconds(), readings.scores(), readings.stages(), readings.schedule(),
        readings.averageSleepStress(), readings.respiration(), readings.totalNapSeconds(),
        readings.issues());
  }

  public SleepSummaryResult getSleepSummary(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var readings = period.rows().values().stream().map(this::measurements).toList();
    return new SleepSummaryResult(SOURCE_TABLE, startDate, endDate, period.coverage(),
        statistics(readings, SleepMeasurements::sleepDurationSeconds, DURATION),
        statistics(readings, SleepMeasurements::overallScorePoints, OVERALL_SCORE));
  }

  public SleepScoresResult getSleepScores(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepScoresResult.Day(
        date, readings.source(), readings.scores(), readings.issues()));
    return new SleepScoresResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  public SleepStagesResult getSleepStages(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepStagesResult.Day(
        date, readings.source(), readings.stages(), readings.issues()));
    return new SleepStagesResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  public SleepScheduleResult getSleepSchedule(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepScheduleResult.Day(
        date, readings.source(), readings.schedule(), readings.issues()));
    return new SleepScheduleResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  public SleepStressResult getSleepStress(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepStressResult.Day(
        date, readings.source(), readings.averageSleepStress(), readings.issues()));
    return new SleepStressResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  public SleepRespirationResult getSleepRespiration(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepRespirationResult.Day(
        date, readings.source(), readings.respiration(), readings.issues()));
    return new SleepRespirationResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  public SleepNapsResult getSleepNaps(LocalDate startDate, LocalDate endDate) {
    var period = load(new DateRange(startDate, endDate));
    var days = mapDays(period, (date, readings) -> new SleepNapsResult.Day(
        date, readings.source(), readings.totalNapSeconds(), readings.issues()));
    return new SleepNapsResult(SOURCE_TABLE, startDate, endDate, period.coverage(), days);
  }

  private Period load(DateRange range) {
    validateRange(range);
    var rows = repository.findByPeriod(properties.profileId(), range.startDate(), range.endDate())
        .stream().collect(Collectors.toMap(SleepRow::calendarDate, Function.identity()));
    return new Period(range, rows);
  }

  private <T> List<T> mapDays(Period period, BiFunction<LocalDate, SleepMeasurements, T> day) {
    var range = period.range();
    return range.startDate().datesUntil(range.endDate().plusDays(1))
        .map(date -> day.apply(date, measurements(period.rows().get(date))))
        .toList();
  }

  private SleepMeasurements measurements(SleepRow row) {
    return new SleepMeasurements(row == null ? null : decodePayload(row));
  }

  GarminSleepPayload decodePayload(SleepRow row) {
    if (row.payload() == null) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON projection is absent.");
    }
    try (var parser = payloadReader.createParser(row.payload())) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        throw new MalformedSleepDataException(row.calendarDate(), "Expected a JSON object.");
      }
      return payloadReader.readValue(parser);
    } catch (JacksonException failure) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON projection is unreadable.",
          failure);
    }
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

  private static Statistics statistics(List<SleepMeasurements> readings,
      Function<SleepMeasurements, Long> measure, String field) {
    var issues = new EnumMap<SleepFieldIssue, Integer>(SleepFieldIssue.class);
    int availableDays = 0;
    int zeroDays = 0;
    long min = Long.MAX_VALUE;
    long max = Long.MIN_VALUE;
    var total = BigDecimal.ZERO;
    for (var day : readings) {
      Long value = measure.apply(day);
      if (value == null) {
        issues.merge(day.issue(field), 1, Integer::sum);
        continue;
      }
      availableDays++;
      if (value == 0) {
        zeroDays++;
      }
      min = Math.min(min, value);
      max = Math.max(max, value);
      total = total.add(BigDecimal.valueOf(value));
    }

    var average = availableDays == 0 ? null
        : total.divide(BigDecimal.valueOf(availableDays), MathContext.DECIMAL128);
    return new Statistics(average, availableDays == 0 ? null : min, availableDays == 0 ? null : max,
        availableDays, issues.getOrDefault(SleepFieldIssue.MISSING_PROPERTY, 0),
        issues.getOrDefault(SleepFieldIssue.JSON_NULL, 0),
        issues.getOrDefault(SleepFieldIssue.INVALID_VALUE, 0), zeroDays);
  }

  private record Period(DateRange range, Map<LocalDate, SleepRow> rows) {

    SleepRecordCoverage coverage() {
      int expectedDays = Math.toIntExact(range.inclusiveDays());
      return new SleepRecordCoverage(expectedDays, rows.size(), expectedDays - rows.size());
    }
  }
}
