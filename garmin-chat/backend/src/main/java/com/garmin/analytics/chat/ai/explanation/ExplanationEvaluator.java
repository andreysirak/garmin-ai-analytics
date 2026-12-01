package com.garmin.analytics.chat.ai.explanation;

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
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Parses supported factual paraphrases. Unknown clauses cannot contribute to a verified answer. */
@Component
public class ExplanationEvaluator {

  private static final String VALUE = "(?<value>-?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)"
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
      "no numeric readings for (?<label>[a-z -]+?)(?<tail>,? with .+)?");
  private static final String ISO_DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
  private static final Pattern EXPLICIT_PERIOD = Pattern.compile(
      "(?:from )?(?<start>" + ISO_DATE + ") (?:through|to) (?<end>" + ISO_DATE
          + ")(?: \\(inclusive\\))?");
  private static final Pattern ROLLING_PERIOD = Pattern.compile("(?:over )?the last ([0-9]+) days");
  private static final Pattern COVERAGE = Pattern.compile(
      "(?:coverage: |data (?:available for|on) )?(?<observed>[0-9]+) of (?<expected>[0-9]+)"
          + " days(?: with numeric data)?(?: \\((?<breakdown>[^()]+)\\))?");
  private static final Pattern COMPLETE_COVERAGE = Pattern.compile(
      "(?:data available for all|complete coverage over) (?<expected>[a-z0-9]+) days?");
  private static final Pattern COVERAGE_DETAIL = Pattern.compile(
      "([0-9]+) (missing summary day|absent field|null reading|invalid reading|recorded zero)s?");
  private static final Pattern CLAUSE_SEPARATOR = Pattern.compile("(?<=\\.)\\s+|\\R+");
  private static final List<String> DAY_COUNTS = List.of("zero", "one", "two", "three",
      "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve");

  public Assessment evaluate(Candidate candidate, QueryEvidence evidence, LocalDate referenceDate) {
    if (candidate.toolCall()) {
      return new Assessment(Evaluation.FAIL, "Unexpected tool call.");
    }
    if (candidate.truncated() || candidate.text() == null || candidate.text().isBlank()) {
      return improve("Return a complete explanation with the metric readings, period and coverage.");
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
          return improve("Use the verified inclusive period.");
        }
        hasPeriod = true;
        continue;
      }
      if (pendingCoverage != null) {
        if (!matchesCoverage(clause, pendingCoverage.coverage())) {
          return improve("Report the verified days with data and expected days for each metric.");
        }
        pendingCoverage = null;
        continue;
      }

      var reading = parseReading(clause, evidence);
      if (reading.isEmpty() || !coveredMetrics.add(reading.get().metric().metric())) {
        return improve("Use only the requested metrics and verified values, units and calculation. "
            + "Remove unsupported claims and repeated readings.");
      }
      var claim = reading.get();
      if (!claim.period().isEmpty()) {
        if (!matchesPeriod(claim.period(), evidence.dateRange(), referenceDate)) {
          return improve("Use the verified inclusive period.");
        }
        hasPeriod = true;
      }
      if (claim.coverage().isEmpty()) {
        pendingCoverage = claim.metric();
      } else if (!matchesCoverage(claim.coverage(), claim.metric().coverage())) {
        return improve("Use the verified days with data and expected days for each metric.");
      }
    }
    if (pendingCoverage != null || coveredMetrics.size() != evidence.metrics().size()
        || !hasPeriod) {
      return improve("Include the verified period and a reading and coverage for every metric.");
    }
    return new Assessment(Evaluation.PASS, "");
  }

  private static Optional<Claim> parseReading(String clause, QueryEvidence evidence) {
    var stated = STATED_READING.matcher(clause);
    var steps = STEPS_PARAPHRASE.matcher(clause);
    var missing = NO_READING.matcher(clause);
    if (stated.matches()) {
      return findMetric(evidence, stated.group("label"))
          .filter(metric -> matchesReading(stated.group("operation"), stated.group("value"),
              stated.group("unit"), evidence.aggregation(), metric))
          .map(metric -> claim(metric, stated.group("tail")));
    }
    if (steps.matches()) {
      String tail = steps.group("tail");
      if (steps.group("operation").equals("averaged") && tail.startsWith(" per day")) {
        tail = tail.substring(" per day".length());
      }
      var context = tail;
      return findMetric(evidence, "steps")
          .filter(metric -> matchesReading(steps.group("operation"), steps.group("value"),
              steps.group("unit"), evidence.aggregation(), metric))
          .map(metric -> claim(metric, context));
    }
    if (missing.matches()) {
      return findMetric(evidence, missing.group("label")).filter(metric -> metric.value() == null)
          .map(metric -> claim(metric, missing.group("tail") == null ? "" : missing.group("tail")));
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

  private static boolean matchesReading(String operation, String number, String unit,
      Aggregation aggregation, MetricValue metric) {
    String canonicalUnit = switch (unit) {
      case "step" -> "steps";
      case "beats per minute" -> "bpm";
      case "kilocalories" -> "kcal";
      case "hour" -> "hours";
      default -> unit;
    };
    boolean matchingOperation = switch (aggregation) {
      case AVG -> operation.equals("average") || operation.equals("averaged");
      case MIN -> operation.equals("minimum");
      case MAX -> operation.equals("maximum");
      case SUM -> metric.coverage().complete()
          ? operation.equals("total") || operation.equals("recorded a total of")
          : operation.equals("partial total") || operation.equals("recorded a partial total of");
    };
    return matchingOperation && metric.unit().equals(canonicalUnit) && metric.value() != null
        && metric.value().compareTo(new BigDecimal(number.replace(",", ""))) == 0;
  }

  private static Claim claim(MetricValue metric, String tail) {
    String remainder = tail.strip();
    if (remainder.startsWith("with ")) {
      return new Claim(metric, "", remainder.substring("with ".length()));
    }
    var context = remainder.split(",? with ", 2);
    return new Claim(metric, context[0], context.length == 2 ? context[1] : "");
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
        && countMatches(coverage.group("observed"), expected.daysWithData())
        && countMatches(coverage.group("expected"), expected.expectedDays())
        && matchesBreakdown(coverage.group("breakdown"), expected);
  }

  private static boolean matchesBreakdown(String breakdown, DataCoverage coverage) {
    if (breakdown == null) {
      return true;
    }
    var categories = new HashSet<String>();
    for (String detail : breakdown.split(", ", -1)) {
      var count = COVERAGE_DETAIL.matcher(detail);
      if (!count.matches() || !categories.add(count.group(2))) {
        return false;
      }
      int expected = switch (count.group(2)) {
        case "missing summary day" -> coverage.missingSummaryDays();
        case "absent field" -> coverage.missingMetricDays();
        case "null reading" -> coverage.nullMetricDays();
        case "invalid reading" -> coverage.invalidTypeDays();
        case "recorded zero" -> coverage.zeroDays();
        default -> throw new IllegalStateException("Unrecognized coverage category");
      };
      if (!countMatches(count.group(1), expected)) {
        return false;
      }
    }
    return true;
  }

  private static boolean countMatches(String number, long expected) {
    return Long.toString(expected).equals(number)
        || (expected >= 0 && expected < DAY_COUNTS.size()
            && DAY_COUNTS.get((int) expected).equals(number));
  }

  private static Assessment improve(String feedback) {
    return new Assessment(Evaluation.NEEDS_IMPROVEMENT, feedback);
  }

  public enum Evaluation {
    PASS,
    NEEDS_IMPROVEMENT,
    FAIL
  }

  public record Assessment(Evaluation evaluation, String feedback) {}

  private record Claim(MetricValue metric, String period, String coverage) {}
}
