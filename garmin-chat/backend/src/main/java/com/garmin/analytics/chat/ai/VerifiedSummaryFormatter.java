package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryEvidence.MetricValue;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

final class VerifiedSummaryFormatter {

  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH);

  private VerifiedSummaryFormatter() {}

  static String format(QueryEvidence evidence) {
    var range = evidence.dateRange();
    var start = DATE.format(range.startDate());
    var end = DATE.format(range.endDate());
    var answer = new StringJoiner("\n");
    answer.add(start.equals(end) ? "On " + start + ":" : "From " + start + " through " + end + ":");
    for (var reading : evidence.metrics()) {
      answer.add(summarize(reading, evidence.aggregation()));
    }
    return answer.toString();
  }

  private static String summarize(MetricValue reading, Aggregation aggregation) {
    var metric = Metric.fromField(reading.metric()).orElseThrow();
    var label = switch (metric) {
      case TOTAL_STEPS -> "daily step count";
      case RESTING_HEART_RATE -> "resting heart rate";
      case ACTIVE_KILOCALORIES -> "daily active energy";
      case SLEEPING_SECONDS -> "daily-summary sleep duration";
    };
    var coverage = reading.coverage();
    if (reading.value() == null) {
      return "Garmin had no eligible readings for " + label + ". " + coverage(coverage);
    }

    var displayed = MetricDisplay.value(metric, aggregation, reading.value());
    var number = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US));
    number.setMaximumFractionDigits(Math.max(0, displayed.scale()));
    var value = (displayed.compareTo(reading.value()) == 0 ? "" : "about ")
        + number.format(displayed) + " " + reading.unit();

    var summary = switch (aggregation) {
      case AVG -> "Your average " + label + " was " + value + ".";
      case MIN -> "Your lowest " + label + " was " + value + ".";
      case MAX -> "Your highest " + label + " was " + value + ".";
      case SUM -> (coverage.complete() ? "The total" : "The partial total")
          + " for " + label + " was " + value + ".";
    };
    return coverage.complete() && coverage.zeroDays() == 0 && !metric.requiresPositiveReading()
        ? summary : summary + " " + coverage(coverage);
  }

  private static String coverage(DataCoverage coverage) {
    var details = new ArrayList<String>();
    addCount(details, coverage.missingSummaryDays(), "day without a daily summary",
        "days without daily summaries");
    addCount(details, coverage.missingMetricDays(), "absent reading", "absent readings");
    addCount(details, coverage.nullMetricDays(), "null reading", "null readings");
    addCount(details, coverage.invalidTypeDays(), "nonnumeric reading", "nonnumeric readings");
    addCount(details, coverage.invalidValueDays(), "negative duration excluded",
        "negative durations excluded");
    addCount(details, coverage.unconfirmedZeroDays(), "unconfirmed zero-duration reading excluded",
        "unconfirmed zero-duration readings excluded");
    addCount(details, coverage.zeroDays() - coverage.unconfirmedZeroDays(),
        "recorded zero included", "recorded zeros included");
    return "Garmin had eligible readings on " + coverage.eligibleDays() + " of "
        + coverage.expectedDays() + " days"
        + (details.isEmpty() ? "" : " (" + String.join(", ", details) + ")") + ".";
  }

  private static void addCount(List<String> details, int count, String singular, String plural) {
    if (count > 0) {
      details.add(count + " " + (count == 1 ? singular : plural));
    }
  }
}
