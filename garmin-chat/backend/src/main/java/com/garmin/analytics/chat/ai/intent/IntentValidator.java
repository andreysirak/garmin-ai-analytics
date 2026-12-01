package com.garmin.analytics.chat.ai.intent;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.AnalyticsSelection;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.PeriodSelection;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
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
import org.springframework.stereotype.Component;

@Component
public class IntentValidator {

  private static final Logger log = LoggerFactory.getLogger(IntentValidator.class);
  private static final int MAX_CLARIFICATION_LENGTH = 240;
  private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  private static final Pattern ISO_DATE_TOKEN = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");

  private final GarminChatProperties garminChatProperties;
  private final Clock clock;

  public IntentValidator(GarminChatProperties garminChatProperties, Clock clock) {
    this.garminChatProperties = garminChatProperties;
    this.clock = clock;
  }

  public LocalDate referenceDate() {
    return LocalDate.now(clock.withZone(garminChatProperties.timezone()));
  }

  public AnalyticalIntent validate(IntentOutput output, LocalDate referenceDate) {
    validateShape(output);
    return switch (output.route()) {
      case ANALYZE -> validateAnalysis(output.selection(), referenceDate);
      case CLARIFY -> new AnalyticalIntent.Clarify(output.target());
      case UNSUPPORTED -> new AnalyticalIntent.Unsupported(output.reason());
    };
  }

  public AnalyticalIntent validateRevision(AnalyticsSelection original, IntentOutput updated,
      String question, LocalDate referenceDate, IncompletePeriod incomplete) {
    try {
      var intent = validate(updated, referenceDate);
      if (intent instanceof AnalyticalIntent.Analyze
          && !preservesExplicitSelection(question, original, updated.selection())) {
        throw incomplete.asRejection();
      }
      return intent;
    } catch (IncompletePeriod stillIncomplete) {
      throw stillIncomplete.asRejection();
    }
  }

  QueryIntent validateSelection(AnalyticsSelection selection, LocalDate referenceDate) {
    var fields = selection.metrics();
    var aggregation = selection.aggregation();
    var period = selection.period();
    if (fields == null || fields.isEmpty() || fields.size() > Metric.values().length
        || aggregation == null) {
      throw new InvalidAnalyticsRequest("Choose one or more supported metrics and a calculation.");
    }
    var metrics = validateMetrics(fields, aggregation);
    if (isRepairablePeriod(period, referenceDate)) {
      throw new IncompletePeriod();
    }
    var range = resolvePeriod(period, referenceDate).orElseThrow(() -> new InvalidAnalyticsRequest(
        "Please provide valid, ordered dates no later than today, or a clear relative period."));
    if (range.inclusiveDays() > garminChatProperties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Please choose a period of at most "
          + garminChatProperties.maxQueryDays() + " calendar days (inclusive).");
    }
    return new QueryIntent(metrics, aggregation, range);
  }

  private static boolean preservesExplicitSelection(String question, AnalyticsSelection original,
      AnalyticsSelection updated) {
    if (!original.metrics().equals(updated.metrics())
        || original.aggregation() != updated.aggregation()) {
      return false;
    }
    var before = original.period();
    var after = updated.period();
    if (before.type() != after.type()
        || (!before.startDate().isEmpty() && !before.startDate().equals(after.startDate()))
        || (!before.endDate().isEmpty() && !before.endDate().equals(after.endDate()))) {
      return false;
    }
    var dates = ISO_DATE_TOKEN.matcher(question).results().map(match -> match.group()).toList();
    return dates.contains(after.startDate()) && dates.contains(after.endDate());
  }

  private AnalyticalIntent.Analyze validateAnalysis(AnalyticsSelection selection,
      LocalDate referenceDate) {
    try {
      return new AnalyticalIntent.Analyze(validateSelection(selection, referenceDate));
    } catch (IncompletePeriod incomplete) {
      throw incomplete;
    } catch (InvalidAnalyticsRequest invalid) {
      log.info("chat_routing_validation_rejected outcome=invalid_analytics_arguments reason={}",
          invalid.getMessage());
      throw new InvalidAnalyticsRequest("The model selected an invalid analysis. "
          + "Please try rephrasing your question.", invalid);
    }
  }

  private static void validateShape(IntentOutput output) {
    boolean consistent = switch (output.route()) {
      case ANALYZE -> output.selection() != null && output.target() == null
          && output.question() == null && output.reason() == null;
      case CLARIFY -> output.selection() == null && output.target() != null
          && output.question() != null && !output.question().isBlank()
          && output.question().length() <= MAX_CLARIFICATION_LENGTH && output.reason() == null;
      case UNSUPPORTED -> output.selection() == null && output.target() == null
          && output.question() == null && output.reason() != null;
    };
    if (!consistent) {
      throw new InvalidAnalyticsRequest("The model returned an inconsistent routing decision. "
          + "Please try rephrasing your question.");
    }
  }

  // Only a missing endpoint in an otherwise valid explicit date pair is safe to revisit.
  private static boolean isRepairablePeriod(PeriodSelection period, LocalDate today) {
    if (period == null || period.type() != PeriodSelection.Type.EXPLICIT || period.days() != 0
        || period.startDate().isEmpty() == period.endDate().isEmpty()) {
      return false;
    }
    String supplied = period.startDate().isEmpty() ? period.endDate() : period.startDate();
    if (!ISO_DATE.matcher(supplied).matches()) {
      return false;
    }
    try {
      LocalDate date = LocalDate.parse(supplied);
      return date.getYear() > 0 && !date.isAfter(today);
    } catch (DateTimeException invalidDate) {
      return false;
    }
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
    return selection.startDate().isEmpty() && selection.endDate().isEmpty()
        && selection.days() == 0
        ? new DateRange(start, end) : null;
  }

  public static final class IncompletePeriod extends InvalidAnalyticsRequest {
    private IncompletePeriod() {
      super("One explicit date is missing. Use the dates in the original question "
          + "or ask for clarification.");
    }

    public InvalidAnalyticsRequest asRejection() {
      return new InvalidAnalyticsRequest("The model selected an invalid analysis. "
          + "Please provide both dates or rephrase your question.", this);
    }
  }
}
