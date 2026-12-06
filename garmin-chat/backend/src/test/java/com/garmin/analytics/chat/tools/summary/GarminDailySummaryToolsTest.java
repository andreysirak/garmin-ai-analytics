package com.garmin.analytics.chat.tools.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.service.summary.GarminDailySummaryService;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

class GarminDailySummaryToolsTest {

  private final GarminDailySummaryService service = mock(GarminDailySummaryService.class);
  private final GarminDailySummaryTools tools = new GarminDailySummaryTools(service);

  @Test
  void exposesFullAndSectionTools() {
    var definitions = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools)
        .build().getToolCallbacks()).map(ToolCallback::getToolDefinition).toList();
    assertThat(definitions).extracting(definition -> definition.name()).containsExactlyInAnyOrder(
        "get_daily_summary_data", "get_movement_data", "get_heart_rate_data",
        "get_calories_data", "get_stress_data", "get_body_battery_data");
    assertThat(definitions).allSatisfy(definition -> {
      assertThat(definition.inputSchema()).contains("startDate", "endDate");
      assertThat(definition.description()).contains("null", "zero", "YYYY-MM-DD");
    });
  }

  @Test
  void delegatesToService() {
    var date = LocalDate.of(2026, 11, 9);
    var records = List.of(new GarminDailySummaryRecord(date,
        ChatTestSupport.JSON.readValue("""
            {"movement":{"steps":{"value":2000}}}
            """, GarminDailySummaryPayload.class)));
    when(service.getDailySummaryData(date, date)).thenReturn(records);
    assertThat(tools.getDailySummaryData(date, date)).isSameAs(records);
  }
  @Test
  void delegatesMovementWithoutLoadingTheFullPayload() {
    var date = LocalDate.of(2026, 11, 9);
    var movement = ChatTestSupport.JSON.readValue("""
        {"steps":{"value":0}}
        """, GarminDailySummaryPayload.Movement.class);
    var readings = List.of(new GarminDailySummarySectionRecord<>(date, movement));
    when(service.getMovementData(date, date)).thenReturn(readings);
    assertThat(tools.getMovementData(date, date)).isSameAs(readings);
  }
}
