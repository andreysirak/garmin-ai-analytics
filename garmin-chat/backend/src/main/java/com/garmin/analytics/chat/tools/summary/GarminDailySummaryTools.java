package com.garmin.analytics.chat.tools.summary;

import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.service.summary.GarminDailySummaryService;
import java.time.LocalDate;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** Read-only Garmin daily summary data for the server-configured profile. */
@Component
public class GarminDailySummaryTools {

  private final GarminDailySummaryService service;

  public GarminDailySummaryTools(GarminDailySummaryService service) {
    this.service = service;
  }

  @Tool(name = "get_daily_summary_data", description = """
      Retrieve original Garmin daily summary readings for an inclusive calendar date range.
      Each result includes the staging calendar date and typed daily measurements:
      movement, calories, heartRate, intensityMinutes, stress, bodyBattery, hydration,
      respiration, pulseOx and jetLag. Dates absent from the result have no staging record. Missing or null
      measurements are unavailable, not zero. Recorded zero is a valid measurement.
      Do not invent missing readings or infer overnight sleep quality from daily-summary
      sleepingSeconds; detailed overnight sleep is a separate data source.
      Supply YYYY-MM-DD dates within the configured query-day limit.
      """)
  public List<GarminDailySummaryRecord> getDailySummaryData(
      @ToolParam(description = "First calendar date YYYY-MM-DD, inclusive.")
      LocalDate startDate,
      @ToolParam(description = "Last calendar date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getDailySummaryData(startDate, endDate),
        GarminDailySummaryRecord::calendarDate);
  }
  @Tool(name = "get_movement_data",
      description = "Retrieve recorded Garmin Movement readings only, for an inclusive "
          + "YYYY-MM-DD calendar date range. Each result contains its calendar date and "
          + "the selected movement measurements; null means unavailable, zero is recorded. "
          + "Do not fabricate missing measurements.")
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>> getMovementData(
      @ToolParam(description = "Start date YYYY-MM-DD, inclusive.") LocalDate startDate,
      @ToolParam(description = "End date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getMovementData(startDate, endDate),
        row -> row.data() == null ? null : row.calendarDate());
  }

  @Tool(name = "get_heart_rate_data",
      description = "Retrieve recorded Garmin HeartRate readings only, for an inclusive "
          + "YYYY-MM-DD calendar date range. Each result contains its calendar date and "
          + "the selected heartRate measurements; null means unavailable, zero is recorded. "
          + "Do not fabricate missing measurements.")
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.HeartRate>> getHeartRateData(
      @ToolParam(description = "Start date YYYY-MM-DD, inclusive.") LocalDate startDate,
      @ToolParam(description = "End date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getHeartRateData(startDate, endDate),
        row -> row.data() == null ? null : row.calendarDate());
  }

  @Tool(name = "get_calories_data",
      description = "Retrieve recorded Garmin Calories readings only, for an inclusive "
          + "YYYY-MM-DD calendar date range. Each result contains its calendar date and "
          + "the selected calories measurements; null means unavailable, zero is recorded. "
          + "Do not fabricate missing measurements.")
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Calories>> getCaloriesData(
      @ToolParam(description = "Start date YYYY-MM-DD, inclusive.") LocalDate startDate,
      @ToolParam(description = "End date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getCaloriesData(startDate, endDate),
        row -> row.data() == null ? null : row.calendarDate());
  }

  @Tool(name = "get_stress_data",
      description = "Retrieve recorded Garmin Stress readings only, for an inclusive "
          + "YYYY-MM-DD calendar date range. Each result contains its calendar date and "
          + "the selected stress measurements; null means unavailable, zero is recorded. "
          + "Do not fabricate missing measurements.")
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Stress>> getStressData(
      @ToolParam(description = "Start date YYYY-MM-DD, inclusive.") LocalDate startDate,
      @ToolParam(description = "End date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getStressData(startDate, endDate),
        row -> row.data() == null ? null : row.calendarDate());
  }

  @Tool(name = "get_body_battery_data",
      description = "Retrieve recorded Garmin BodyBattery readings only, for an inclusive "
          + "YYYY-MM-DD calendar date range. Each result contains its calendar date and "
          + "the selected bodyBattery measurements; null means unavailable, zero is recorded. "
          + "Do not fabricate missing measurements.")
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.BodyBattery>> getBodyBatteryData(
      @ToolParam(description = "Start date YYYY-MM-DD, inclusive.") LocalDate startDate,
      @ToolParam(description = "End date YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> service.getBodyBatteryData(startDate, endDate),
        row -> row.data() == null ? null : row.calendarDate());
  }
}
