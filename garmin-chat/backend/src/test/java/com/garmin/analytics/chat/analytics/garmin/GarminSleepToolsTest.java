package com.garmin.analytics.chat.analytics.garmin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import com.garmin.analytics.chat.repository.GarminSleepRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.DefaultToolCallResultConverter;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

class GarminSleepToolsTest {
  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private final GarminSleepRepository repository = mock(GarminSleepRepository.class);
  private final GarminSleepTools tools = new GarminSleepTools(new GarminSleepService(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK));

  @Test
  void exposesOneDateRangeTool() {
    var definitions = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools)
            .build().getToolCallbacks())
        .map(ToolCallback::getToolDefinition).toList();
    assertThat(definitions).hasSize(1);
    var definition = definitions.getFirst();
    assertThat(definition.name()).isEqualTo("get_sleep_data");
    assertThat(definition.description()).contains("zero", "YYYY-MM-DD", "Do not estimate");
    var schema = ChatTestSupport.JSON.readTree(definition.inputSchema());
    assertThat(schema.path("properties").size()).isEqualTo(2);
    assertThat(schema.path("required").toString()).contains("startDate", "endDate");
  }

  @Test
  void returnsRawReadingsAndKeepsTheStagingDate() {
    var payload = ChatTestSupport.JSON.readValue("""
        {"sleepTimeSeconds":null,"awakeSleepSeconds":0,"napTimeSeconds":1200}
        """, GarminSleepPayload.class);
    var records = List.of(new GarminSleepRecord(DATE, payload));
    when(repository.findByPeriod(ChatTestSupport.PROPERTIES.profileId(), DATE, DATE))
        .thenReturn(records);
    var result = ChatTestSupport.JSON.readTree(
        new DefaultToolCallResultConverter().convert(tools.getSleepData(DATE, DATE), List.class));
    assertThat(result.size()).isEqualTo(1);
    assertThat(result.get(0).path("calendarDate").asString()).isEqualTo(DATE.toString());
    assertThat(result.get(0).path("payload").path("awakeSleepSeconds").asLong()).isZero();
    assertThat(result.get(0).path("payload").path("napTimeSeconds").asLong()).isEqualTo(1200);
  }
}
