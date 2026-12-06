package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.YESTERDAY;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.Movement;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.MovementValue;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.dao.DataAccessResourceFailureException;

class ChatDiagnosticsIT {

  @Test
  void correlatesModelTurnsAndToolReadsWhileKeepingReadingsInOptInDiagnostics() {
    try (var normal = new Capture("com.garmin.analytics.chat", Level.INFO);
         var trace = new Capture("garmin.chat.diagnostics", Level.DEBUG)) {
      var requestIds = new ArrayList<String>();
      var summary = mock(GarminDailySummaryRepository.class);
      when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY)).thenAnswer(invocation -> {
        requestIds.add(MDC.get("chatRequestId"));
        var steps = new MovementValue(null, new BigDecimal("54321"), null);
        return List.of(new GarminDailySummarySectionRecord<>(
            YESTERDAY, new Movement(steps, null, null, null)));
      });
      var chat = service(summary, mock(GarminSleepRepository.class), prompt -> {
        requestIds.add(MDC.get("chatRequestId"));
        return prompt.getInstructions().getLast() instanceof ToolResponseMessage
            ? response("Garmin recorded 54321 steps.") : toolCalls(tool("get_movement_data", DATES));
      });

      try (var correlation = MDC.putCloseable("chatRequestId", "outer")) {
        assertThat(chat.answer("private user question").answer())
            .isEqualTo("Garmin recorded 54321 steps.");
        assertThat(MDC.get("chatRequestId")).isEqualTo("outer");
      }

      assertThat(requestIds).hasSize(3).containsOnly(requestIds.getFirst());
      assertThat(requestIds.getFirst()).isNotBlank().isNotEqualTo("outer");
      assertThat(normal.events.list).allSatisfy(event ->
          assertThat(event.getMDCPropertyMap()).containsEntry("chatRequestId", requestIds.getFirst()));
      assertThat(normal.text()).contains("model_started turn=1", "model_completed turn=2",
          "tool_calls=1", "tool_calls=0", "chat_completed model_calls=2",
          "elapsed_ms=", "prompt_sha256=")
          .doesNotContain("private user question", "54321", "2026-11-15");
      assertThat(trace.text()).contains("event=model_request", "event=model_response",
          "get_movement_data", "private user question", "54321", "2026-11-15");
    }
  }

  @Test
  void keepsDatabaseFailureDetailsOutOfLogsWithDiagnosticsDisabled() {
    try (var normal = new Capture("com.garmin.analytics.chat", Level.INFO);
         var trace = new Capture("garmin.chat.diagnostics", Level.OFF)) {
      var summary = mock(GarminDailySummaryRepository.class);
      when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY))
          .thenThrow(new DataAccessResourceFailureException("private readings"));
      var chat = service(summary, mock(GarminSleepRepository.class),
          prompt -> toolCalls(tool("get_movement_data", DATES)));

      assertThatThrownBy(() -> chat.answer("private user question"))
          .isInstanceOf(DataAccessResourceFailureException.class);
      assertThat(normal.text()).contains("chat_failed", "model_calls=1")
          .doesNotContain("private readings", "private user question", "2026-11-15");
      assertThat(trace.events.list).isEmpty();
    }
  }

  private static final class Capture implements AutoCloseable {
    private final Logger logger;
    private final Level previous;
    private final ListAppender<ILoggingEvent> events = new ListAppender<>() {
      @Override
      protected void append(ILoggingEvent event) {
        event.prepareForDeferredProcessing();
        super.append(event);
      }
    };

    Capture(String name, Level level) {
      logger = (Logger) LoggerFactory.getLogger(name);
      previous = logger.getLevel();
      logger.setLevel(level);
      events.start();
      logger.addAppender(events);
    }

    String text() {
      return events.list.stream().map(ILoggingEvent::getFormattedMessage)
          .collect(java.util.stream.Collectors.joining("\n"));
    }

    @Override
    public void close() {
      logger.detachAppender(events);
      logger.setLevel(previous);
      events.stop();
    }
  }
}
