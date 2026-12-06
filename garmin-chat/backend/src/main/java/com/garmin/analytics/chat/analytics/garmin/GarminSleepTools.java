package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.model.sleep.SleepByDateResult;
import com.garmin.analytics.chat.model.sleep.SleepNapsResult;
import com.garmin.analytics.chat.model.sleep.SleepRespirationResult;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult;
import com.garmin.analytics.chat.model.sleep.SleepScoresResult;
import com.garmin.analytics.chat.model.sleep.SleepStagesResult;
import com.garmin.analytics.chat.model.sleep.SleepStressResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult;
import java.time.LocalDate;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** Sleep analytics for the server-selected Garmin profile. */
@Component
public class GarminSleepTools {

  private static final String FIRST_DATE = "First Garmin calendar date, YYYY-MM-DD, inclusive.";
  private static final String LAST_DATE =
      "Last Garmin calendar date, YYYY-MM-DD, inclusive, through today.";
  private static final String DAILY_RANGE = """
      Provide both inclusive dates as YYYY-MM-DD within the configured query-day limit.
      Results include each requested date.
      A null source means no record. Unavailable readings are omitted and explained in
      unavailableFields. An explicit zero is a recorded measurement.
      """;

  private final SleepAnalyticsService analytics;

  public GarminSleepTools(SleepAnalyticsService analytics) {
    this.analytics = analytics;
  }

  @Tool(name = "get_sleep_by_date", description = """
      Inspect all supported sleep readings for one Garmin calendar date. Returns sleep and nap
      durations in seconds, score points, stage durations and percentages, qualifiers, UTC and
      Garmin-local sleep times, a unitless sleep stress index, and breaths per minute, as available.
      Provide the Garmin attribution date as YYYY-MM-DD. A null source means no record.
      Unavailable readings are omitted and listed in unavailableFields. Zero is a recorded reading.
      """)
  public SleepByDateResult getSleepByDate(
      @ToolParam(description = "Garmin attribution date in YYYY-MM-DD, through today.")
      LocalDate date) {
    return analytics.getSleepByDate(date);
  }

  @Tool(name = "get_sleep_summary", description = """
      Summarize sleep over a period when averages or ranges are needed.
      Returns mean, minimum, maximum, and coverage separately for duration in seconds and overall
      score in points. Only valid readings contribute, and statistics are null if none exist.
      Provide both inclusive dates as YYYY-MM-DD within the configured query-day limit.
      Coverage counts missing rows, absent fields, explicit nulls, invalid values, and recorded
      zeros. Zero contributes to the calculations.
      """)
  public SleepSummaryResult getSleepSummary(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepSummary(startDate, endDate);
  }

  @Tool(name = "get_sleep_scores", description = """
      Review Garmin sleep quality over a period. Returns overall score points,
      stage percentages, and Garmin qualifiers. Sleep duration is a separate measurement.
      """ + DAILY_RANGE)
  public SleepScoresResult getSleepScores(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepScores(startDate, endDate);
  }

  @Tool(name = "get_sleep_stages", description = """
      Review nightly sleep stage durations over a period. Returns deep, light,
      REM, awake, and unmeasurable time in seconds when recorded.
      """ + DAILY_RANGE)
  public SleepStagesResult getSleepStages(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepStages(startDate, endDate);
  }

  @Tool(name = "get_sleep_schedule", description = """
      Review recorded sleep and wake times over a period. Returns UTC
      instants and Garmin-local wall-clock timestamps separately. Garmin's attributed date
      can differ from the local start date.
      """ + DAILY_RANGE)
  public SleepScheduleResult getSleepSchedule(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepSchedule(startDate, endDate);
  }

  @Tool(name = "get_sleep_stress", description = """
      Retrieve Garmin's recorded average sleep stress index by day over a
      period. The index is unitless and describes the recorded sleep period.
      """ + DAILY_RANGE)
  public SleepStressResult getSleepStress(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepStress(startDate, endDate);
  }

  @Tool(name = "get_sleep_respiration", description = """
      Retrieve recorded average, lowest, and highest sleep
      respiration by day over a period, in breaths per minute.
      """ + DAILY_RANGE)
  public SleepRespirationResult getSleepRespiration(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepRespiration(startDate, endDate);
  }

  @Tool(name = "get_sleep_naps", description = """
      Retrieve recorded nap duration by day over a period, in seconds. The
      staged source provides a daily total only.
      """ + DAILY_RANGE)
  public SleepNapsResult getSleepNaps(
      @ToolParam(description = FIRST_DATE) LocalDate startDate,
      @ToolParam(description = LAST_DATE) LocalDate endDate) {
    return analytics.getSleepNaps(startDate, endDate);
  }
}
