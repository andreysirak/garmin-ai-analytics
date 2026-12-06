package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.SleepResults.Availability;
import com.garmin.analytics.chat.model.sleep.SleepResults.Naps;
import com.garmin.analytics.chat.model.sleep.SleepResults.Observation;
import com.garmin.analytics.chat.model.sleep.SleepResults.ObservationCoverage;
import com.garmin.analytics.chat.model.sleep.SleepResults.RecordCoverage;
import com.garmin.analytics.chat.model.sleep.SleepResults.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepResults.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepResults.ScoredQualifier;
import com.garmin.analytics.chat.model.sleep.SleepResults.Scores;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepDay;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepDetails;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepSeries;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepSummary;
import com.garmin.analytics.chat.model.sleep.SleepResults.Source;
import com.garmin.analytics.chat.model.sleep.SleepResults.Stages;
import com.garmin.analytics.chat.model.sleep.SleepResults.Statistics;
import com.garmin.analytics.chat.model.sleep.SleepResults.Stress;
import com.garmin.analytics.chat.model.sleep.SleepResults.SummaryDay;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

@Service
public class SleepAnalyticsService {

  private final SleepAnalyticsRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;

  public SleepAnalyticsService(SleepAnalyticsRepository repository, GarminChatProperties properties,
      Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  public SleepDay<SleepDetails> getSleepByDate(LocalDate date) {
    return readDays(new DateRange(date, date), SleepPayload::details).days().getFirst();
  }

  public SleepSummary getSleepSummary(DateRange range) {
    var daily = readDays(range, payload -> new SummaryDay(payload.seconds("sleepTimeSeconds"),
        payload.scoreValue("overall")));
    return new SleepSummary(daily, statistics(daily.days(), SummaryDay::sleepDurationSeconds),
        statistics(daily.days(), SummaryDay::overallScorePoints));
  }

  public SleepSeries<Scores> getSleepScores(DateRange range) {
    return readDays(range, SleepPayload::scores);
  }

  public SleepSeries<Stages> getSleepStages(DateRange range) {
    return readDays(range, SleepPayload::stages);
  }

  public SleepSeries<Schedule> getSleepSchedule(DateRange range) {
    return readDays(range, SleepPayload::schedule);
  }

  public SleepSeries<Stress> getSleepStress(DateRange range) {
    return readDays(range, SleepPayload::stress);
  }

  public SleepSeries<Respiration> getSleepRespiration(DateRange range) {
    return readDays(range, SleepPayload::respiration);
  }

  public SleepSeries<Naps> getSleepNaps(DateRange range) {
    return readDays(range, SleepPayload::naps);
  }

  private <T> SleepSeries<T> readDays(DateRange range, Function<SleepPayload, T> measurements) {
    validateRange(range);
    var rows = repository.findSleep(range).stream()
        .collect(Collectors.toMap(SleepRow::calendarDate, SleepRow::measurements));
    var days = range.startDate().datesUntil(range.endDate().plusDays(1)).map(date -> {
      var payload = new SleepPayload(rows.get(date));
      return new SleepDay<>(date, payload.source(), measurements.apply(payload));
    }).toList();
    return new SleepSeries<>(range,
        new RecordCoverage(days.size(), rows.size(), days.size() - rows.size()), days);
  }

  private void validateRange(DateRange range) {
    LocalDate today = LocalDate.now(clock.withZone(properties.timezone()));
    if (range == null || range.startDate() == null || range.endDate() == null
        || range.startDate().getYear() < 1 || range.endDate().getYear() > 9999
        || range.endDate().isBefore(range.startDate()) || range.endDate().isAfter(today)) {
      throw new InvalidAnalyticsRequest("Provide valid, ordered sleep dates no later than today.");
    }
    if (range.inclusiveDays() > properties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Choose at most " + properties.maxQueryDays()
          + " calendar days (inclusive).");
    }
  }

  private static Statistics statistics(List<SleepDay<SummaryDay>> days,
      Function<SummaryDay, Observation<Long>> reading) {
    var counts = new EnumMap<Availability, Integer>(Availability.class);
    var values = days.stream().map(SleepDay::measurements).map(reading).toList();
    var valid = values.stream().filter(value -> value.availability() == Availability.AVAILABLE)
        .map(Observation::value).sorted().toList();
    for (var value : values) {
      counts.merge(value.availability(), 1, Integer::sum);
    }
    int missingRecords = counts.getOrDefault(Availability.MISSING_RECORD, 0);
    int missingProperties = counts.getOrDefault(Availability.MISSING_PROPERTY, 0);
    int jsonNulls = counts.getOrDefault(Availability.JSON_NULL, 0);
    int zeroDays = (int) valid.stream().filter(value -> value == 0).count();
    var coverage = new ObservationCoverage(days.size(), valid.size(),
        missingRecords + missingProperties + jsonNulls, missingRecords, missingProperties,
        jsonNulls, counts.getOrDefault(Availability.INVALID_VALUE, 0), zeroDays);
    if (valid.isEmpty()) {
      return new Statistics(null, null, null, coverage);
    }
    var total = valid.stream().map(BigDecimal::valueOf).reduce(BigDecimal.ZERO, BigDecimal::add);
    var average = total.divide(BigDecimal.valueOf(valid.size()), MathContext.DECIMAL128);
    return new Statistics(average, valid.getFirst(), valid.getLast(), coverage);
  }

  private record SleepPayload(JsonNode root) {

    Source source() {
      if (root == null) {
        return null;
      }
      return new Source(SleepAnalyticsRepository.SOURCE_TABLE,
          read(node -> integer(node, 1, Long.MAX_VALUE), "id"),
          read(node -> node.isString() ? LocalDate.parse(node.asString()) : null, "calendarDate"),
          read(node -> node.isBoolean() ? node.asBoolean() : null, "sleepFromDevice"));
    }

    SleepDetails details() {
      return new SleepDetails(seconds("sleepTimeSeconds"), scores(), stages(), schedule(), stress(),
          respiration(), naps());
    }

    Scores scores() {
      return new Scores(score("overall"), score("deepPercentage"), score("lightPercentage"),
          score("remPercentage"), qualifier("totalDuration"), qualifier("stress"),
          qualifier("awakeCount"), qualifier("restlessness"));
    }

    Stages stages() {
      return new Stages(seconds("deepSleepSeconds"), seconds("lightSleepSeconds"),
          seconds("remSleepSeconds"), seconds("awakeSleepSeconds"),
          seconds("unmeasurableSleepSeconds"));
    }

    Schedule schedule() {
      return new Schedule(read(SleepPayload::instant, "sleepStartTimestampGMT"),
          read(SleepPayload::instant, "sleepEndTimestampGMT"),
          read(SleepPayload::wallTime, "sleepStartTimestampLocal"),
          read(SleepPayload::wallTime, "sleepEndTimestampLocal"));
    }

    Stress stress() {
      return new Stress(read(SleepPayload::nonnegativeDecimal, "avgSleepStress"));
    }

    Respiration respiration() {
      return new Respiration(read(SleepPayload::nonnegativeDecimal, "averageRespirationValue"),
          read(SleepPayload::nonnegativeDecimal, "lowestRespirationValue"),
          read(SleepPayload::nonnegativeDecimal, "highestRespirationValue"));
    }

    Naps naps() {
      return new Naps(seconds("napTimeSeconds"));
    }

    Observation<Long> seconds(String field) {
      return read(node -> integer(node, 0, Long.MAX_VALUE), field);
    }

    Observation<Long> scoreValue(String component) {
      return read(node -> integer(node, 0, 100), "sleepScores", component, "value");
    }

    private ScoredQualifier score(String component) {
      return new ScoredQualifier(scoreValue(component), qualifier(component));
    }

    private Observation<String> qualifier(String component) {
      return read(node -> node.isString() && !node.asString().isBlank() ? node.asString() : null,
          "sleepScores", component, "qualifierKey");
    }

    private <T> Observation<T> read(Function<JsonNode, T> convert, String... path) {
      if (root == null) {
        return new Observation<>(Availability.MISSING_RECORD, null);
      }
      JsonNode node = root;
      for (String field : path) {
        if (!node.isObject()) {
          return new Observation<>(Availability.INVALID_VALUE, null);
        }
        node = node.get(field);
        if (node == null) {
          return new Observation<>(Availability.MISSING_PROPERTY, null);
        }
        if (node.isNull()) {
          return new Observation<>(Availability.JSON_NULL, null);
        }
      }

      T value;
      try {
        value = convert.apply(node);
      } catch (DateTimeException invalidDate) {
        value = null;
      }
      return new Observation<>(value == null ? Availability.INVALID_VALUE : Availability.AVAILABLE,
          value);
    }

    private static Long integer(JsonNode node, long min, long max) {
      if (!node.isIntegralNumber() || !node.canConvertToLong()) {
        return null;
      }
      long value = node.asLong();
      return value >= min && value <= max ? value : null;
    }

    private static BigDecimal nonnegativeDecimal(JsonNode node) {
      if (!node.isNumber()) {
        return null;
      }
      BigDecimal value = node.decimalValue();
      return value.signum() >= 0 ? value : null;
    }

    private static Instant instant(JsonNode node) {
      Long millis = integer(node, Long.MIN_VALUE, Long.MAX_VALUE);
      return millis == null ? null : Instant.ofEpochMilli(millis);
    }

    private static LocalDateTime wallTime(JsonNode node) {
      // Garmin encodes the wall-clock components as epoch milliseconds on a UTC timeline.
      Instant encoded = instant(node);
      return encoded == null ? null : LocalDateTime.ofInstant(encoded, ZoneOffset.UTC);
    }
  }
}
