package com.garmin.analytics.chat.analytics.garmin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.SleepNapsResult;
import com.garmin.analytics.chat.model.sleep.SleepScheduleResult;
import com.garmin.analytics.chat.model.sleep.SleepSummaryResult;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.DefaultToolCallResultConverter;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

class GarminSleepToolsTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private static final long PROFILE = ChatTestSupport.PROPERTIES.profileId();

  private final SleepAnalyticsRepository repository = mock(SleepAnalyticsRepository.class);
  private final GarminSleepTools tools = new GarminSleepTools(new SleepAnalyticsService(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK));
  private final DefaultToolCallResultConverter converter = new DefaultToolCallResultConverter();

  @Test
  void exposesEightDescribedToolsWithRequiredDateOnlyInputs() {
    var byName = Map.of(
        "get_sleep_by_date", "one Garmin calendar date",
        "get_sleep_summary", "mean, minimum, maximum",
        "get_sleep_scores", "score points",
        "get_sleep_stages", "REM, awake",
        "get_sleep_schedule", "wall-clock",
        "get_sleep_stress", "unitless",
        "get_sleep_respiration", "breaths per minute",
        "get_sleep_naps", "daily total only");
    var definitions = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools)
            .build().getToolCallbacks())
        .map(ToolCallback::getToolDefinition).toList();

    assertThat(definitions).extracting(definition -> definition.name())
        .containsExactlyInAnyOrderElementsOf(byName.keySet());
    for (var definition : definitions) {
      assertThat(definition.description()).contains(byName.get(definition.name()), "YYYY-MM-DD",
          "configured profile", "Zero is a recorded value", "recorded=false",
          "Never estimate or substitute missing values", "reported coverage");
      var schema = ChatTestSupport.JSON.readTree(definition.inputSchema());
      var required = schema.path("required");
      List<String> inputs = definition.name().equals("get_sleep_by_date")
          ? List.of("date") : List.of("startDate", "endDate");
      assertThat(schema.path("properties").size()).isEqualTo(inputs.size());
      assertThat(required.size()).isEqualTo(inputs.size());
      for (String input : inputs) {
        assertThat(required.toString()).contains("\"" + input + "\"");
        var property = schema.path("properties").path(input);
        assertThat(property.path("type").asString()).isEqualTo("string");
        assertThat(property.path("description").asString()).contains("YYYY-MM-DD");
      }
    }
  }

  @Test
  void serializesOnlyRelevantFieldsAndKeepsZeroSeparateFromUnavailableData() {
    var end = DATE.plusDays(2);
    when(repository.findByPeriod(PROFILE, DATE, end)).thenReturn(Map.of(
        DATE, payload( """
            {"napTimeSeconds":0,"id":100,"calendarDate":"2026-11-09","sleepFromDevice":true}
            """),
        DATE.plusDays(1), payload( """
            {"napTimeSeconds":null,"id":101,"calendarDate":"2026-11-10","sleepFromDevice":false}
            """)));

    var result = ChatTestSupport.JSON.readTree(
        converter.convert(tools.getSleepNaps(DATE, end), SleepNapsResult.class));
    assertThat(result.path("startDate").asString()).isEqualTo("2026-11-09");
    assertThat(result.path("endDate").asString()).isEqualTo("2026-11-11");
    var days = result.path("days");
    assertThat(days.size()).isEqualTo(3);
    assertThat(days.get(0).path("totalNapSeconds").isIntegralNumber()).isTrue();
    assertThat(days.get(0).path("totalNapSeconds").asLong()).isZero();
    assertThat(days.get(0).path("recorded").asBoolean()).isTrue();
    assertThat(days.get(1).has("totalNapSeconds")).isFalse();
    assertThat(days.get(1).path("recorded").asBoolean()).isTrue();
    assertThat(days.get(2).path("recorded").isBoolean()).isTrue();
    assertThat(days.get(2).path("recorded").asBoolean()).isFalse();
    assertThat(days.get(2).size()).isEqualTo(2);
    assertThat(result.toString()).doesNotContain("profileId", "sourceTable", "unavailableFields", "payload");
  }

  @Test
  void serializesUtcAndLocalTimesAsIsoStringsAndSummaryWithoutDailyDetails() {
    when(repository.findByPeriod(PROFILE, DATE, DATE)).thenReturn(Map.of(
        DATE, payload( """
            {"sleepStartTimestampGMT":0,"sleepStartTimestampLocal":3600000}
            """)));

    var schedule = ChatTestSupport.JSON.readTree(
        converter.convert(tools.getSleepSchedule(DATE, DATE), SleepScheduleResult.class))
        .path("days").path(0).path("schedule");
    assertThat(schedule.path("sleepStartUtc").asString()).isEqualTo("1970-01-01T00:00:00Z");
    assertThat(schedule.path("sleepStartLocal").asString()).isEqualTo("1970-01-01T01:00:00");
    assertThat(schedule.has("sleepEndUtc")).isFalse();

    var summary = ChatTestSupport.JSON.readTree(
        converter.convert(tools.getSleepSummary(DATE, DATE), SleepSummaryResult.class));
    assertThat(summary.has("days")).isFalse();
    assertThat(summary.path("sleepDurationSeconds").path("average").isNull()).isTrue();
    assertThat(summary.path("sleepDurationSeconds").path("availableDays").asInt()).isZero();
  }
  private static GarminSleepPayload payload(String json) {
    return ChatTestSupport.JSON.readValue(json, GarminSleepPayload.class);
  }
}
