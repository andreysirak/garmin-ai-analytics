package com.garmin.analytics.chat.support;

import static org.mockito.Mockito.mock;

import com.garmin.analytics.chat.config.AdvisorConfiguration;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.GarminChatService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import com.garmin.analytics.chat.service.sleep.impl.GarminSleepServiceImpl;
import com.garmin.analytics.chat.service.summary.impl.GarminDailySummaryServiceImpl;
import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

public final class ChatTestSupport {

  public static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC);
  public static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 15);
  public static final String DATES =
      """
      {"startDate":"2026-11-15","endDate":"2026-11-15"}
      """;
  public static final GarminChatProperties PROPERTIES = new GarminChatProperties(
      123L, ZoneId.of("Europe/Oslo"), 1024, 31);
  public static final JsonMapper JSON = new JsonMapper();

  private ChatTestSupport() {}

  public static ChatAnswer answer(GarminChatService chat, String question) {
    return chat.answer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), question);
  }

  public static GarminChatService service(ChatModel model) {
    return service(mock(GarminDailySummaryRepository.class), mock(GarminSleepRepository.class),
        model);
  }

  public static GarminChatService service(GarminDailySummaryRepository summary,
      GarminSleepRepository sleep, ChatModel model) {
    return service(summary, sleep, model, CLOCK);
  }

  public static GarminChatService service(GarminDailySummaryRepository summary,
      GarminSleepRepository sleep, ChatModel model, Clock clock) {
    var configuration = new OllamaChatConfiguration();
    var ollamaStub = new ChatModel() {
      @Override
      public OllamaChatOptions getOptions() {
        return OllamaChatOptions.builder().build();
      }

      @Override
      public ChatResponse call(Prompt prompt) {
        return model.call(prompt);
      }
    };
    var manager = ToolCallingManager.builder()
        .toolExecutionExceptionProcessor(configuration.garminToolExecutionExceptionProcessor())
        .build();
    var sleepTools = new GarminSleepTools(new GarminSleepServiceImpl(sleep, PROPERTIES, clock));
    var summaryTools = new GarminDailySummaryTools(
        new GarminDailySummaryServiceImpl(summary, PROPERTIES, clock));
    var advisors = new AdvisorConfiguration();
    try {
      var chatClient = configuration.garminChatClient(
          ChatClient.builder(ollamaStub, ObservationRegistry.NOOP, null, null,
              ToolCallingAdvisor.builder().toolCallingManager(manager)),
          sleepTools, summaryTools, new ClassPathResource("prompts/garmin-tool-chat-system.txt"),
          PROPERTIES, clock, advisors.conversationAdvisors(inMemorySessions(), 2048),
          advisors.promptBudget(8192, PROPERTIES, sleepTools, summaryTools));
      return new GarminChatServiceImpl(chatClient, mock(ConversationService.class));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  public static SessionService inMemorySessions() {
    return DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build()).build();
  }

  public static AssistantMessage.ToolCall tool(String name, String arguments) {
    return new AssistantMessage.ToolCall(name, "function", name, arguments);
  }

  public static ChatResponse toolCalls(AssistantMessage.ToolCall... calls) {
    return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
        .toolCalls(List.of(calls)).build())));
  }

  public static ChatResponse response(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }
}
