package com.garmin.analytics.chat.support;

import static org.mockito.Mockito.mock;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import com.garmin.analytics.chat.service.sleep.impl.GarminSleepServiceImpl;
import com.garmin.analytics.chat.service.summary.impl.GarminDailySummaryServiceImpl;
import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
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
      123L, ZoneId.of("Europe/Oslo"), 8192, 1024, 31);
  public static final JsonMapper JSON = new JsonMapper();

  private ChatTestSupport() {}

  public static GarminChatService service(ChatModel model) {
    return service(mock(GarminDailySummaryRepository.class), mock(GarminSleepRepository.class),
        model, () -> ChatModelAvailability.Status.AVAILABLE, Duration.ofSeconds(5));
  }

  public static GarminChatService service(GarminDailySummaryRepository summary,
      GarminSleepRepository sleep, ChatModel model) {
    return service(summary, sleep, model, () -> ChatModelAvailability.Status.AVAILABLE,
        Duration.ofSeconds(5));
  }

  public static GarminChatService service(GarminDailySummaryRepository summary,
      GarminSleepRepository sleep, ChatModel model, ChatModelAvailability availability,
      Duration timeout) {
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
    var advisor = ToolCallingAdvisor.builder()
        .toolCallingManager(ToolCallingManager.builder()
            .toolExecutionExceptionProcessor(configuration.garminToolExecutionExceptionProcessor())
            .build())
        .build();
    var chatClient = configuration.garminChatClient(
        ChatClient.builder(ollamaStub).defaultAdvisors(advisor),
        new ChatModelTurnAdvisor(PROPERTIES, new ChatDiagnostics(JSON), new PromptBudget(PROPERTIES)),
        new GarminSleepTools(new GarminSleepServiceImpl(sleep, PROPERTIES, CLOCK)),
        new GarminDailySummaryTools(new GarminDailySummaryServiceImpl(summary, PROPERTIES, CLOCK)),
        new ClassPathResource("prompts/garmin-tool-chat-system.txt"));
    return new GarminChatServiceImpl(new ChatExecutionProperties(timeout), chatClient, availability,
        PROPERTIES, CLOCK);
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
