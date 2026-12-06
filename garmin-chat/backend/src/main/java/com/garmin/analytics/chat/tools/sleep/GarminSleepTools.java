package com.garmin.analytics.chat.tools.sleep;

import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import com.garmin.analytics.chat.service.sleep.GarminSleepService;
import java.time.LocalDate;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** Read-only Garmin sleep data for the configured profile. */
@Component
public class GarminSleepTools {

  private final GarminSleepService sleepService;

  public GarminSleepTools(GarminSleepService sleepService) {
    this.sleepService = sleepService;
  }

  @Tool(name = "get_sleep_data", description = """
      Retrieve recorded Garmin sleep readings for an inclusive Garmin calendar date range.
      Returns one record per available staging date, with the original Garmin sleep measurements.
      A date absent from the returned records has no recorded sleep data. Missing or null fields
      mean unavailable measurements; zero is a valid recorded measurement. Durations are in
      seconds; Garmin timestamps are encoded as epoch milliseconds (GMT or Garmin-local wall
      clock as named); respiration is in breaths/minute. Sleep score points and percentages
      are recorded Garmin values. Do not estimate or fabricate absent values.
      Provide both dates as YYYY-MM-DD within the configured date-range limit.
      """)
  public List<GarminSleepRecord> getSleepData(
      @ToolParam(description = "First Garmin calendar date, YYYY-MM-DD, inclusive.")
      LocalDate startDate,
      @ToolParam(description = "Last Garmin calendar date, YYYY-MM-DD, inclusive, no later than today.")
      LocalDate endDate) {
    return ChatExecutionContext.read(() -> sleepService.getSleepData(startDate, endDate),
        GarminSleepRecord::calendarDate);
  }
}
