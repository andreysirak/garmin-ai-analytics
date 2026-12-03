package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.MetricDisplay;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.PeriodSelection.Type;
import com.garmin.analytics.chat.model.PeriodSelection;
import com.garmin.analytics.chat.model.QueryEvidence.MetricValue;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Parses supported factual paraphrases. Unknown clauses cannot contribute to a verified answer. */
@Component
public class ExplanationEvaluator {

  private static final String VALUE = "(?<approx>about |approximately )?(?<value>-?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)"
      + "(?:\\.[0-9]+)?)";
  private static final String UNIT = "(?<unit>steps?|bpm|beats per minute|kcal|kilocalories|hours?)\\b";
  private static final String CALCULATION = "(?<operation>partial total|total|average|maximum|minimum)";
  private static final Pattern STATED_READING = Pattern.compile(
      "(?:your )?" + CALCULATION + " (?:for )?(?<label>[a-z -]+?)(?::| was| is) "
          + VALUE + " " + UNIT + "(?<tail>.*)");
  private static final Pattern STEPS_PARAPHRASE = Pattern.compile(
      "you (?<operation>averaged|recorded a total of|recorded a partial total of) "
          + VALUE + " (?<unit>steps?)\\b(?<tail>.*)");
  private static final Pattern NO_READING = Pattern.compile(
      "no (?:numeric|eligible) readings for (?<label>[a-z -]+?)(?<tail>,? with .+)?");
  private static final String ISO_DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
  private static final Pattern EXPLICIT_PERIOD = Pattern.compile(
      "(?:from )?(?<start>" + ISO_DATE + ") (?:through|to) (?<end>" + ISO_DATE
          + ")(?: \\(inclusive\\))?");
  private static final Pattern ROLLING_PERIOD = Pattern.compile("(?:over )?the last ([0-9]+) days");
  private static final Pattern COVERAGE = Pattern.compile(
      "(?:coverage: |data (?:available for|on) )?(?<observed>[0-9]+) of (?<expected>[0-9]+)"
          + " days(?<basis> with numeric data| with eligible readings)?(?: \\((?<breakdown>[^()]+)\\))?");
  private static final Pattern COMPLETE_COVERAGE = Pattern.compile(
      "(?:data available for all|complete coverage over) (?<expected>[a-z0-9]+) days?");
  private static final Pattern COVERAGE_DETAIL = Pattern.compile(
      "([0-9]+) (missing summary day|absent field|null reading|invalid reading|recorded zero|unconfirmed zero-duration reading|negative duration)s?(?: excluded)?");
  private static final Pattern CLAUSE_SEPARATOR = Pattern.compile("(?<=\\.)\\s+|\\R+");
  private static final List<String> DAY_COUNTS = List.of("zero", "one", "two", "three",
      "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve");

  public Assessment evaluate(Candidate candidate, QueryEvidence evidence, LocalDate referenceDate) {
    if (candidate.toolCall()) {
      return new Assessment(Evaluation.FAIL, Failure.UNEXPECTED_TOOL_CALL);
    }
    if (candidate.truncated() || candidate.text() == null || candidate.text().isBlank()) {
      return improve(Failure.INCOMPLETE_TEXT);
    }

    var coveredMetrics = new HashSet<String>();
    MetricValue pendingCoverage = null;
    boolean hasPeriod = false;
    for (String part : CLAUSE_SEPARATOR.split(candidate.text().strip())) {
      String clause = part.strip().toLowerCase(Locale.ROOT).replaceAll("\\h+", " ");
      if (clause.isEmpty()) {
        continue;
      }
      if (clause.endsWith(".")) {
        clause = clause.substring(0, clause.length() - 1);
      }
      if (clause.startsWith("period: ") || clause.startsWith("from ")) {
        if (!matchesPeriod(clause.replaceFirst("^period: ", ""), evidence.dateRange(),
            referenceDate)) {
          return improve(Failure.WRONG_PERIOD);
        }
        hasPeriod = true;
        continue;
      }
      if (pendingCoverage != null) {
        if (!matchesCoverage(clause, pendingCoverage.coverage())) {
          return improve(Failure.WRONG_COVERAGE);
        }
        pendingCoverage = null;
        continue;
      }

      var reading = parseReading(clause);
      if (reading.isEmpty()) {
        return improve(Failure.UNRECOGNIZED_CLAIM);
      }
      var claim = reading.get();
      var requested = findMetric(evidence, claim.label());
      if (requested.isEmpty()) {
        return improve(Failure.UNREQUESTED_METRIC);
      }
      var metric = requested.get();
      if (!coveredMetrics.add(metric.metric())) {
        return improve(Failure.DUPLICATE_METRIC);
      }
      var failure = validateReading(claim, evidence.aggregation(), metric);
      if (failure != Failure.NONE) {
        return improve(failure);
      }
      if (!claim.period().isEmpty()) {
        if (!matchesPeriod(claim.period(), evidence.dateRange(), referenceDate)) {
          return improve(Failure.WRONG_PERIOD);
        }
        hasPeriod = true;
      }
      if (claim.coverage().isEmpty()) {
        pendingCoverage = metric;
      } else if (!matchesCoverage(claim.coverage(), metric.coverage())) {
        return improve(Failure.WRONG_COVERAGE);
      }
    }
    if (pendingCoverage != null || coveredMetrics.size() != evidence.metrics().size()
        || !hasPeriod) {
      return improve(Failure.MISSING_FACTS);
    }
    return new Assessment(Evaluation.PASS, Failure.NONE);
  }

  private static Optional<Claim> parseReading(String clause) {
    var stated = STATED_READING.matcher(clause);
    if (stated.matches()) {
      return Optional.of(claim(stated.group("label"), stated, stated.group("tail")));
    }
    var steps = STEPS_PARAPHRASE.matcher(clause);
    if (steps.matches()) {
      String tail = steps.group("tail");
      if (steps.group("operation").equals("averaged") && tail.startsWith(" per day")) {
        tail = tail.substring(" per day".length());
      }
      return Optional.of(claim("steps", steps, tail));
    }
    var missing = NO_READING.matcher(clause);
    if (missing.matches()) {
      var tail = missing.group("tail");
      var coverage = tail == null ? "" : tail.replaceFirst("^,? with ", "");
      return Optional.of(new Claim(missing.group("label"), null, null, null, false, "", coverage));
    }
    return Optional.empty();
  }

  private static Optional<MetricValue> findMetric(QueryEvidence evidence, String label) {
    return evidence.metrics().stream().filter(metric -> {
      var kind = Metric.fromField(metric.metric()).orElseThrow();
      return kind.meaning().equals(label) || switch (kind) {
        case TOTAL_STEPS -> Set.of("steps", "daily steps", "step count").contains(label);
        case RESTING_HEART_RATE -> Set.of("resting heart rate", "resting pulse").contains(label);
        case ACTIVE_KILOCALORIES -> Set.of("active calories", "active energy").contains(label);
        case SLEEPING_SECONDS -> Set.of("daily-summary sleep duration", "recorded daily sleep")
            .contains(label);
      };
    }).findFirst();
  }

  private static Failure validateReading(Claim claim, Aggregation aggregation, MetricValue metric) {
    if (claim.value() == null) {
      return metric.value() == null ? Failure.NONE : Failure.WRONG_VALUE;
    }
    String canonicalUnit = switch (claim.unit()) {
      case "step" -> "steps";
      case "beats per minute" -> "bpm";
      case "kilocalories" -> "kcal";
      case "hour" -> "hours";
      default -> claim.unit();
    };
    String operation = claim.operation();
    boolean matchingOperation = switch (aggregation) {
      case AVG -> operation.equals("average") || operation.equals("averaged");
      case MIN -> operation.equals("minimum");
      case MAX -> operation.equals("maximum");
      case SUM -> metric.coverage().complete()
          ? operation.equals("total") || operation.equals("recorded a total of")
          : operation.equals("partial total") || operation.equals("recorded a partial total of");
    };
    if (!matchingOperation) {
      return Failure.WRONG_CALCULATION;
    }
    if (!metric.unit().equals(canonicalUnit)) {
      return Failure.WRONG_UNIT;
    }
    var exact = metric.value();
    if (exact == null) {
      return Failure.WRONG_VALUE;
    }
    if (exact.compareTo(claim.value()) == 0) {
      return Failure.NONE;
    }
    var kind = Metric.fromField(metric.metric()).orElseThrow();
    return claim.approximate() && MetricDisplay.value(kind, aggregation, exact).compareTo(claim.value()) == 0
        ? Failure.NONE : Failure.WRONG_VALUE;
  }

  private static Claim claim(String label, Matcher reading, String tail) {
    String remainder = tail.strip();
    var context = remainder.startsWith("with ")
        ? new String[] {"", remainder.substring("with ".length())}
        : remainder.split(",? with ", 2);
    return new Claim(label, reading.group("operation"),
        new BigDecimal(reading.group("value").replace(",", "")), reading.group("unit"),
        reading.group("approx") != null, context[0], context.length == 2 ? context[1] : "");
  }

  private static boolean matchesPeriod(String phrase, DateRange expected, LocalDate referenceDate) {
    var explicit = EXPLICIT_PERIOD.matcher(phrase);
    if (explicit.matches()) {
      return expected.startDate().toString().equals(explicit.group("start"))
          && expected.endDate().toString().equals(explicit.group("end"));
    }
    Type type = switch (phrase) {
      case "today" -> Type.TODAY;
      case "yesterday" -> Type.YESTERDAY;
      case "last week" -> Type.LAST_WEEK;
      case "this week" -> Type.THIS_WEEK;
      case "last month" -> Type.LAST_MONTH;
      case "this month" -> Type.THIS_MONTH;
      default -> null;
    };
    if (type != null) {
      return new PeriodSelection(type, "", "", 0).resolve(referenceDate)
          .filter(expected::equals).isPresent();
    }
    var rolling = ROLLING_PERIOD.matcher(phrase);
    return rolling.matches() && countMatches(rolling.group(1), expected.inclusiveDays())
        && new PeriodSelection(Type.LAST_N_DAYS, "", "", Math.toIntExact(expected.inclusiveDays()))
            .resolve(referenceDate).filter(expected::equals).isPresent();
  }

  private static boolean matchesCoverage(String clause, DataCoverage expected) {
    var complete = COMPLETE_COVERAGE.matcher(clause);
    if (complete.matches()) {
      return expected.complete()
          && countMatches(complete.group("expected"), expected.expectedDays());
    }
    var coverage = COVERAGE.matcher(clause);
    return coverage.matches()
        && (expected.daysWithData() == expected.eligibleDays()
            || !" with numeric data".equals(coverage.group("basis")))
        && countMatches(coverage.group("observed"), expected.eligibleDays())
        && countMatches(coverage.group("expected"), expected.expectedDays())
        && matchesBreakdown(coverage.group("breakdown"), expected);
  }

  private static boolean matchesBreakdown(String breakdown, DataCoverage coverage) {

    var categories = new HashSet<String>();
    for (String detail : breakdown == null ? new String[0] : breakdown.split(", ", -1)) {
      var count = COVERAGE_DETAIL.matcher(detail);
      if (!count.matches() || !categories.add(count.group(2))) {
        return false;
      }
      int expected = switch (count.group(2)) {
        case "missing summary day" -> coverage.missingSummaryDays();
        case "absent field" -> coverage.missingMetricDays();
        case "null reading" -> coverage.nullMetricDays();
        case "invalid reading" -> coverage.invalidTypeDays();
        case "recorded zero" -> coverage.zeroDays() - coverage.unconfirmedZeroDays();
        case "unconfirmed zero-duration reading" -> coverage.unconfirmedZeroDays();
        case "negative duration" -> coverage.invalidValueDays();
        default -> throw new IllegalStateException("Unrecognized coverage category");
      };
      boolean exclusion = count.group(2).equals("unconfirmed zero-duration reading")
          || count.group(2).equals("negative duration");
      if (!countMatches(count.group(1), expected) || exclusion != detail.endsWith(" excluded")) {
        return false;
      }
    }
    return (coverage.unconfirmedZeroDays() == 0 || categories.contains("unconfirmed zero-duration reading"))
        && (coverage.invalidValueDays() == 0 || categories.contains("negative duration"));
  }

  private static boolean countMatches(String number, long expected) {
    return Long.toString(expected).equals(number)
        || (expected >= 0 && expected < DAY_COUNTS.size()
            && DAY_COUNTS.get((int) expected).equals(number));
  }

  private static Assessment improve(Failure failure) {
    return new Assessment(Evaluation.NEEDS_IMPROVEMENT, failure);
  }

  public enum Evaluation {
    PASS,
    NEEDS_IMPROVEMENT,
    FAIL
  }

  public enum Failure {
    NONE(""),
    UNEXPECTED_TOOL_CALL("Unexpected tool call."),
    INCOMPLETE_TEXT("Return a complete explanation with readings, period and coverage."),
    UNRECOGNIZED_CLAIM("Use only supported metric statements and remove unsupported claims."),
    UNREQUESTED_METRIC("Report only the metrics in the verified evidence."),
    DUPLICATE_METRIC("Report each requested metric once."),
    WRONG_VALUE("Use the verified value or its permitted rounding marked as approximate."),
    WRONG_UNIT("Use the verified unit for each metric."),
    WRONG_CALCULATION("Use the verified calculation and label incomplete totals as partial."),
    WRONG_COVERAGE("Use the eligible and expected day counts and report the sleep exclusions."),
    WRONG_PERIOD("Use the verified inclusive period."),
    MISSING_FACTS("Include the verified period and a reading and coverage for every metric.");

    private final String feedback;

    Failure(String feedback) {
      this.feedback = feedback;
    }
  }

  public record Assessment(Evaluation evaluation, Failure failure) {
    public String feedback() {
      return failure.feedback;
    }
  }

  private record Claim(String label, String operation, BigDecimal value, String unit,
                       boolean approximate, String period, String coverage) {}
}
