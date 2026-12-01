package com.garmin.analytics.chat.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Optional;
import java.util.regex.Pattern;

/** Unresolved period supplied by the model. Explicit dates are inclusive ISO calendar dates. */
public record PeriodSelection(
    @JsonProperty(required = true) Type type,
    String startDate,
    String endDate,
    Integer days) {

  private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  /** Omitted fields have neutral values; semantic validation still rejects conflicting values. */
  public PeriodSelection {
    startDate = startDate == null ? "" : startDate;
    endDate = endDate == null ? "" : endDate;
    days = days == null ? 0 : days;
  }

  public Optional<DateRange> resolve(LocalDate today) {
    if (type == null) {
      return Optional.empty();
    }
    try {
      var range = selectedRange(today);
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

  /** A missing endpoint can be repaired only when the other is a valid, nonfuture date. */
  public boolean hasRepairableMissingEndpoint(LocalDate today) {
    if (type != Type.EXPLICIT || days != 0 || startDate.isEmpty() == endDate.isEmpty()) {
      return false;
    }
    String supplied = startDate.isEmpty() ? endDate : startDate;
    return parseExplicitDate(supplied).filter(date -> !date.isAfter(today)).isPresent();
  }

  private DateRange selectedRange(LocalDate today) {
    return switch (type) {
      case EXPLICIT -> explicitRange();
      case LAST_N_DAYS -> rollingRange(today);
      case LAST_WEEK -> {
        var monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        yield relativeRange(monday.minusWeeks(1), monday.minusDays(1));
      }
      case THIS_WEEK -> relativeRange(
          today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today);
      case LAST_MONTH -> relativeRange(
          today.withDayOfMonth(1).minusMonths(1), today.withDayOfMonth(1).minusDays(1));
      case THIS_MONTH -> relativeRange(today.withDayOfMonth(1), today);
      case YESTERDAY -> relativeRange(today.minusDays(1), today.minusDays(1));
      case TODAY -> relativeRange(today, today);
    };
  }

  private DateRange explicitRange() {
    if (days != 0) {
      return null;
    }
    var start = parseExplicitDate(startDate);
    var end = parseExplicitDate(endDate);
    return start.isPresent() && end.isPresent() ? new DateRange(start.get(), end.get()) : null;
  }

  private static Optional<LocalDate> parseExplicitDate(String value) {
    if (!ISO_DATE.matcher(value).matches()) {
      return Optional.empty();
    }
    try {
      var date = LocalDate.parse(value);
      return date.getYear() > 0 ? Optional.of(date) : Optional.empty();
    } catch (DateTimeException invalidDate) {
      return Optional.empty();
    }
  }

  private DateRange rollingRange(LocalDate today) {
    if (days <= 0 || !startDate.isEmpty() || !endDate.isEmpty()) {
      return null;
    }
    return new DateRange(today.minusDays(days), today.minusDays(1));
  }

  private DateRange relativeRange(LocalDate start, LocalDate end) {
    return startDate.isEmpty() && endDate.isEmpty()
        && days == 0
        ? new DateRange(start, end) : null;
  }

  public enum Type {
    EXPLICIT, LAST_N_DAYS, LAST_WEEK, THIS_WEEK, LAST_MONTH, THIS_MONTH, YESTERDAY, TODAY
  }
}
