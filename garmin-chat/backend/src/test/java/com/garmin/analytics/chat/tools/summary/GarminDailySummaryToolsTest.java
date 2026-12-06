package com.garmin.analytics.chat.tools.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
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
  void exposesOneRetrievalTool() {
    var definitions = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools)
        .build().getToolCallbacks()).map(ToolCallback::getToolDefinition).toList();
    assertThat(definitions).hasSize(1);
    assertThat(definitions.getFirst().name()).isEqualTo("get_daily_summary_data");
    assertThat(definitions.getFirst().inputSchema()).contains("startDate", "endDate");
    assertThat(definitions.getFirst().description()).contains("null", "zero", "YYYY-MM-DD");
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
}
