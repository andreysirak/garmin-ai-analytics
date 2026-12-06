package com.garmin.analytics.chat.tools.summary;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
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
    return service.getDailySummaryData(startDate, endDate);
  }
}
