package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.JSON;
import static com.garmin.analytics.chat.support.ChatTestSupport.PROPERTIES;
import static com.garmin.analytics.chat.support.ChatTestSupport.YESTERDAY;
import static com.garmin.analytics.chat.support.ChatTestSupport.answer;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.Movement;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.MovementValue;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

class GarminChatFlowIT {

  private static final long PROFILE = 123L;
  private final GarminDailySummaryRepository summary = mock(GarminDailySummaryRepository.class);
  private final GarminSleepRepository sleep = mock(GarminSleepRepository.class);
  private final AtomicInteger modelCalls = new AtomicInteger();

  @Test
  void answersAnOrdinaryQuestionWithoutCallingTools() {
    var chat = service(summary, sleep, prompt -> {
      modelCalls.incrementAndGet();
      assertThat(prompt.getSystemMessage().getText()).contains("2026-11-16", "Europe/Oslo", "31");
      assertThat(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks())
          .extracting(callback -> callback.getToolDefinition().name())
          .containsExactlyInAnyOrder("get_sleep_data", "get_daily_summary_data", "get_movement_data",
              "get_heart_rate_data", "get_calories_data", "get_stress_data", "get_body_battery_data");
      return response("A mile is about 1.61 kilometres.");
    });

    assertThat(answer(chat, "What is a mile?"))
        .isEqualTo(new ChatAnswer("A mile is about 1.61 kilometres.", null, null));
    assertThat(modelCalls).hasValue(1);
    verifyNoInteractions(summary, sleep);
  }

  @Test
  void resolvesTheCurrentDateForEachRequestInTheConfiguredTimezone() {
    var clock = mock(Clock.class);
    when(clock.withZone(PROPERTIES.timezone())).thenReturn(
        Clock.fixed(Instant.parse("2026-11-16T22:59:59Z"), PROPERTIES.timezone()),
        Clock.fixed(Instant.parse("2026-11-16T23:00:01Z"), PROPERTIES.timezone()));
    var systemMessages = new ArrayList<String>();
    var chat = service(summary, sleep, prompt -> {
      systemMessages.add(prompt.getSystemMessage().getText());
      return response("Hello.");
    }, clock);
    var owner = UUID.randomUUID();
    var conversationId = UUID.randomUUID();

    chat.answer(owner, conversationId, UUID.randomUUID(), "Hello");
    chat.answer(owner, conversationId, UUID.randomUUID(), "Hello again");

    assertThat(systemMessages).hasSize(2);
    assertThat(systemMessages.get(0))
        .contains("Today is 2026-11-16 in Europe/Oslo. Each Garmin tool call accepts at most 31");
    assertThat(systemMessages.get(1))
        .contains("Today is 2026-11-17 in Europe/Oslo. Each Garmin tool call accepts at most 31");
    verifyNoInteractions(summary, sleep);
  }

  @Test
  void passesLanguageDateAndSleepSummaryInstructionsToTheModel() {
    var chat = service(summary, sleep, request -> {
      String instructions = request.getSystemMessage().getText();
      assertThat(instructions)
          .contains("2026-11-16", "Europe/Oslo", "31",
              "Answer in the language of the user's latest question",
              "последнюю неделю", "seven completed calendar days ending yesterday",
              "convert recorded seconds to hours and minutes",
              "Never say \"not recorded\" for a date that has a sleep record",
              "Do not infer that a night was \"good\" or \"poor\"");
      assertThat(request.getUserMessage().getText()).isEqualTo("Как я спал последнюю неделю?");
      return response("Для ответа мне нужны данные Garmin.");
    });

    assertThat(answer(chat, "Как я спал последнюю неделю?").answer())
        .isEqualTo("Для ответа мне нужны данные Garmin.");
    verifyNoInteractions(summary, sleep);
  }

  @ParameterizedTest
  @CsvSource({"true, You took zero steps.", "false, No steps were recorded for that date."})
  void distinguishesZeroFromNoRecords(boolean hasRecord, String answer) {
    when(summary.findMovementByPeriod(PROFILE, YESTERDAY, YESTERDAY))
        .thenReturn(hasRecord ? List.of(zeroSteps()) : List.of());

    var chat = service(summary, sleep, prompt -> {
      if (modelCalls.incrementAndGet() == 1) {
        return toolCalls(tool("get_movement_data", DATES));
      }
      var readings = JSON.readTree(results(prompt).getFirst().responseData());
      if (hasRecord) {
        assertThat(readings.at("/0/data/steps/value").decimalValue()).isEqualByComparingTo("0");
        assertThat(readings.at("/0/data/steps/goal").isNull()).isTrue();
      } else {
        assertThat(readings.isArray()).isTrue();
        assertThat(readings.isEmpty()).isTrue();
      }
      return response(answer);
    });

    assertThat(answer(chat, "Steps yesterday?")).isEqualTo(new ChatAnswer(answer, null, null));
    assertThat(modelCalls).hasValue(2);
    verify(summary).findMovementByPeriod(PROFILE, YESTERDAY, YESTERDAY);
    verifyNoMoreInteractions(summary);
    verifyNoInteractions(sleep);
  }

  @Test
  void answersAfterReceivingBothMovementAndSleepResults() {
    when(summary.findMovementByPeriod(PROFILE, YESTERDAY, YESTERDAY))
        .thenReturn(List.of(zeroSteps()));
    var payload = JSON.readValue("{\"sleepTimeSeconds\":28800}", GarminSleepPayload.class);
    when(sleep.findByPeriod(PROFILE, YESTERDAY, YESTERDAY))
        .thenReturn(List.of(new GarminSleepRecord(YESTERDAY, payload)));

    var chat = service(summary, sleep, prompt -> {
      if (modelCalls.incrementAndGet() == 1) {
        return toolCalls(tool("get_movement_data", DATES), tool("get_sleep_data", DATES));
      }
      assertThat(results(prompt)).extracting(ToolResponseMessage.ToolResponse::name)
          .containsExactly("get_movement_data", "get_sleep_data");
      assertThat(results(prompt).getLast().responseData()).contains("28800");
      return response("Garmin recorded zero steps and eight hours of sleep.");
    });

    assertThat(answer(chat, "How much did I walk and sleep yesterday?").answer())
        .isEqualTo("Garmin recorded zero steps and eight hours of sleep.");
    assertThat(modelCalls).hasValue(2);
    verify(summary).findMovementByPeriod(PROFILE, YESTERDAY, YESTERDAY);
    verify(sleep).findByPeriod(PROFILE, YESTERDAY, YESTERDAY);
    verifyNoMoreInteractions(summary, sleep);
  }

  @ParameterizedTest
  @CsvSource({"get_movement_data,2026-11-17,2026-11-17,no later than today",
      "get_sleep_data,2026-11-16,2026-11-15,no later than today",
      "get_sleep_data,2026-11-99,2026-11-15,YYYY-MM-DD",
      "get_movement_data,2026-01-01,2026-11-15,at most 31"})
  void invalidToolDatesNeverReachRepositories(
      String name, String start, String end, String validation) {
    var chat = service(summary, sleep, prompt -> {
      if (modelCalls.incrementAndGet() == 1) {
        return toolCalls(tool(name, """
            {"startDate":"%s","endDate":"%s"}
            """.formatted(start, end)));
      }
      assertThat(results(prompt).getFirst().responseData()).contains(validation);
      return response("Please choose a valid date range.");
    });

    assertThat(answer(chat, "Readings for this period?"))
        .isEqualTo(new ChatAnswer("Please choose a valid date range.", null, null));
    assertThat(modelCalls).hasValue(2);
    verifyNoInteractions(summary, sleep);
  }

  @Test
  void rejectsAnUnregisteredToolWithoutLoadingDataOrRunningAnotherModelTurn() {
    var chat = service(summary, sleep, prompt -> {
      modelCalls.incrementAndGet();
      return toolCalls(tool("arbitrary_query", "{}"));
    });

    assertThatThrownBy(() -> answer(chat, "Readings?")).isInstanceOf(IllegalStateException.class);
    assertThat(modelCalls).hasValue(1);
    verifyNoInteractions(summary, sleep);
  }

  @Test
  void reusesOnlyTheSelectedConversationsIntentAndRetrievesFreshReadings() {
    var chat = service(summary, sleep, prompt -> {
      int round = modelCalls.incrementAndGet();
      if (round == 1) {
        return response("Which week?");
      }
      if (round == 2) {
        assertThat(prompt.getInstructions()).extracting(message -> message.getText())
            .endsWith("Steps in November?", "Which week?", "The 15th");
        return toolCalls(tool("get_movement_data", DATES));
      }
      if (round == 3) {
        assertThat(results(prompt)).hasSize(1);
        return response("No readings.");
      }
      assertThat(prompt.getInstructions()).hasSize(2);
      return response("New conversation.");
    });
    var owner = UUID.randomUUID();
    var id = UUID.randomUUID();
    chat.answer(owner, id, UUID.randomUUID(), "Steps in November?");
    chat.answer(owner, id, UUID.randomUUID(), "The 15th");
    chat.answer(owner, UUID.randomUUID(), UUID.randomUUID(), "Hello");
    verify(summary).findMovementByPeriod(PROFILE, YESTERDAY, YESTERDAY);
    assertThat(modelCalls).hasValue(4);
  }

  private static List<ToolResponseMessage.ToolResponse> results(Prompt prompt) {
    assertThat(prompt.getInstructions().getLast()).isInstanceOf(ToolResponseMessage.class);
    return ((ToolResponseMessage) prompt.getInstructions().getLast()).getResponses();
  }

  private static GarminDailySummarySectionRecord<Movement> zeroSteps() {
    return new GarminDailySummarySectionRecord<>(YESTERDAY,
        new Movement(new MovementValue(null, BigDecimal.ZERO, null), null, null, null));
  }
}
