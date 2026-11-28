package com.garmin.analytics.chat.analytics.impl;

import com.garmin.analytics.chat.analytics.AnalysisHandler;
import com.garmin.analytics.chat.analytics.AnalysisResult;
import com.garmin.analytics.chat.analytics.GarminAnalyticsService;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.PeriodSelection;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
public class GarminAnalyticsServiceImpl
    implements GarminAnalyticsService, AnalysisHandler<QueryIntent> {

  private static final Logger log = LoggerFactory.getLogger(GarminAnalyticsServiceImpl.class);

  private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  private final DailySummaryRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;
  private final ChatDiagnostics diagnostics;

  public GarminAnalyticsServiceImpl(DailySummaryRepository repository, GarminChatProperties properties,
      Clock clock, ChatDiagnostics diagnostics) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
    this.diagnostics = diagnostics;
  }

  @Override
  public LocalDate referenceDate() {
    return LocalDate.now(clock.withZone(properties.timezone()));
  }

  @Override
  public QueryEvidence aggregate(List<String> fields, Aggregation aggregation,
      PeriodSelection period, LocalDate referenceDate) {
    return aggregateValidated(validateRequest(fields, aggregation, period, referenceDate));
  }

  @Override
  public Class<QueryIntent> requestType() {
    return QueryIntent.class;
  }

  @Override
  public AnalysisResult<QueryEvidence> execute(QueryIntent intent) {
    var evidence = aggregateValidated(intent);
    return new AnalysisResult<>(evidence, evidence.dateRange(), noDataMessage(evidence));
  }

  private String noDataMessage(QueryEvidence evidence) {
    if (evidence.metrics().stream().anyMatch(metric -> metric.value() != null)) {
      return null;
    }
    if (evidence.metrics().stream().allMatch(metric -> metric.coverage().summaryDays() == 0)) {
      return "No Garmin daily summaries are available for this period.";
    }
    return "Garmin summaries are available, but none contain a numeric reading "
        + "for the requested metrics. Coverage is 0 of "
        + evidence.metrics().getFirst().coverage().expectedDays() + " days.";
  }

  private QueryEvidence aggregateValidated(QueryIntent intent) {
    diagnostics.record("sql_request", intent);
    long started = System.nanoTime();
    try {
      var evidence = verifiedEvidence(intent, repository.aggregate(intent));
      log.info("sql_completed query=metric-aggregation metrics={} aggregation={} days={} "
              + "elapsed_ms={}", intent.metrics(), intent.aggregation(),
          intent.range().inclusiveDays(),
          (System.nanoTime() - started) / 1_000_000);
      diagnostics.record("sql_evidence", evidence);
      return evidence;
    } catch (RuntimeException failure) {
      log.warn("sql_failed query=metric-aggregation elapsed_ms={} error_type={}",
          (System.nanoTime() - started) / 1_000_000, failure.getClass().getSimpleName());
      if (failure instanceof TransactionException transactionFailure) {
        throw new DataRetrievalFailureException("Garmin aggregation transaction failed",
            transactionFailure);
      }
      throw failure;
    }
  }

  @Override
  public QueryIntent validateRequest(List<String> fields, Aggregation aggregation,
      PeriodSelection period, LocalDate referenceDate) {
    if (fields == null || fields.isEmpty() || fields.size() > Metric.values().length
        || aggregation == null) {
      throw new InvalidAnalyticsRequest("Choose one or more supported metrics and a calculation.");
    }
    var metrics = validateMetrics(fields, aggregation);
    var range = resolvePeriod(period, referenceDate).orElseThrow(() -> new InvalidAnalyticsRequest(
        "Please provide valid, ordered dates no later than today, or a clear relative period."));
    if (range.inclusiveDays() > properties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Please choose a period of at most "
          + properties.maxQueryDays() + " calendar days (inclusive).");
    }
    return new QueryIntent(metrics, aggregation, range);
  }

  private List<Metric> validateMetrics(List<String> fields, Aggregation aggregation) {
    var metrics = new ArrayList<Metric>();
    for (String field : fields) {
      var metric = Metric.fromField(field).orElseThrow(() ->
          new InvalidAnalyticsRequest("Choose a supported Garmin metric."));
      if (metrics.contains(metric)) {
        throw new InvalidAnalyticsRequest("Choose each Garmin metric only once.");
      }
      if (!metric.supports(aggregation)) {
        throw new InvalidAnalyticsRequest(
            "That calculation is unavailable for " + metric.meaning() + ". Choose "
                + metric.supportedAggregations() + ".");
      }
      metrics.add(metric);
    }
    return metrics;
  }

  private Optional<DateRange> resolvePeriod(PeriodSelection selection, LocalDate today) {
    if (selection == null || selection.type() == null) {
      return Optional.empty();
    }
    try {
      var range = selectedRange(selection, today);
      if (range == null || range.startDate().getYear() < 1
          || range.endDate().isBefore(range.startDate()) || range.endDate().isAfter(today)) {
        return Optional.empty();
      }
      return Optional.of(range);
    } catch (DateTimeException | ArithmeticException invalidSelection) {
      // Model-generated dates are untrusted. Never query with malformed/ambiguous values.
      return Optional.empty();
    }
  }

  private DateRange selectedRange(PeriodSelection selection, LocalDate today) {
    return switch (selection.type()) {
      case EXPLICIT -> explicitRange(selection);
      case LAST_N_DAYS -> rollingRange(selection, today);
      case LAST_WEEK -> {
        var monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        yield relativeRange(selection, monday.minusWeeks(1), monday.minusDays(1));
      }
      case THIS_WEEK -> relativeRange(selection,
          today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today);
      case LAST_MONTH -> relativeRange(selection,
          today.withDayOfMonth(1).minusMonths(1), today.withDayOfMonth(1).minusDays(1));
      case THIS_MONTH -> relativeRange(selection, today.withDayOfMonth(1), today);
      case YESTERDAY -> relativeRange(selection, today.minusDays(1), today.minusDays(1));
      case TODAY -> relativeRange(selection, today, today);
    };
  }

  private DateRange explicitRange(PeriodSelection selection) {
    if (selection.days() != 0 || !ISO_DATE.matcher(selection.startDate()).matches()
        || !ISO_DATE.matcher(selection.endDate()).matches()) {
      return null;
    }
    return new DateRange(LocalDate.parse(selection.startDate()),
        LocalDate.parse(selection.endDate()));
  }

  private DateRange rollingRange(PeriodSelection selection, LocalDate today) {
    if (selection.days() <= 0 || !selection.startDate().isEmpty() || !selection.endDate().isEmpty()) {
      return null;
    }
    return new DateRange(today.minusDays(selection.days()), today.minusDays(1));
  }

  private DateRange relativeRange(PeriodSelection selection, LocalDate start, LocalDate end) {
    return selection.startDate().isEmpty() && selection.endDate().isEmpty() && selection.days() == 0
        ? new DateRange(start, end) : null;
  }

  private QueryEvidence verifiedEvidence(QueryIntent intent, List<MetricAggregation> results) {
    validateResults(intent, results);
    var values = results.stream().map(result -> new QueryEvidence.MetricValue(
        result.metric().field(), result.value(), result.unit(), result.coverage())).toList();
    return new QueryEvidence(intent.aggregation(), intent.range(), values);
  }

  private void validateResults(QueryIntent intent, List<MetricAggregation> results) {
    long expectedDays = intent.range().inclusiveDays();
    if (results == null || results.size() != intent.metrics().size()) {
      throw new DataRetrievalFailureException("Garmin aggregation results are incomplete");
    }
    for (int index = 0; index < results.size(); index++) {
      var result = results.get(index);
      var metric = intent.metrics().get(index);
      if (result == null || result.metric() != metric
          || result.aggregation() != intent.aggregation()
          || !intent.range().equals(result.range()) || !metric.unit().equals(result.unit())
          || result.coverage() == null || result.coverage().expectedDays() != expectedDays
          || (result.value() == null) != (result.coverage().daysWithData() == 0)) {
        throw new DataRetrievalFailureException(
            "Garmin aggregation results do not match the query");
      }
    }
  }
}
