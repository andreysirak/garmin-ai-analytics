package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.CLOCK;
import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.PROPERTIES;
import static com.garmin.analytics.chat.support.ChatTestSupport.inMemorySessions;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.garmin.analytics.chat.GarminChatApplication;
import com.garmin.analytics.chat.config.AdvisorConfiguration;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.controller.ChatExceptionHandler;
import com.garmin.analytics.chat.controller.ConversationController;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.sleep.GarminSleepService;
import com.garmin.analytics.chat.service.summary.GarminDailySummaryService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.session.SessionService;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.HttpClientsProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ChatConfigurationIT {

  private final ApplicationContextRunner runner = new ApplicationContextRunner()
      .withInitializer(new ConfigDataApplicationContextInitializer())
      .withUserConfiguration(GarminChatApplication.class)
      .withPropertyValues("GARMIN_CHAT_DB_PASSWORD=synthetic-only", "GARMIN_CHAT_PROFILE_ID=123");

  @Test
  void wiresTheActualApplicationAndConfigurationWithoutDatabaseOrOllamaConnections() {
    runner.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(ConversationController.class);
      assertThat(context).hasSingleBean(ChatExceptionHandler.class);
      assertThat(context).hasSingleBean(GarminChatService.class);
      assertThat(context).hasSingleBean(GarminChatServiceImpl.class);
      assertThat(context).hasSingleBean(ChatModel.class);
      assertThat(context).hasSingleBean(ChatClient.Builder.class);
      assertThat(context).hasSingleBean(ChatClient.class);
      assertThat(context).hasSingleBean(GarminSleepRepository.class);
      assertThat(context).hasSingleBean(GarminDailySummaryRepository.class);
      assertThat(context).hasSingleBean(GarminSleepService.class);
      assertThat(context).hasSingleBean(GarminDailySummaryService.class);
      assertThat(context).hasSingleBean(GarminSleepTools.class);
      assertThat(context).hasSingleBean(GarminDailySummaryTools.class);
      assertThat(context.getBean(GarminChatService.class))
          .isSameAs(context.getBean(GarminChatServiceImpl.class));
      assertThat(context.getBean(HttpClientsProperties.class).getReadTimeout())
          .isEqualTo(Duration.ofSeconds(300));
      assertThat(context.getBean(ClientHttpRequestFactoryBuilder.class))
          .isInstanceOf(JdkClientHttpRequestFactoryBuilder.class);
      assertThat(context.getBean(JdbcTemplate.class).getQueryTimeout()).isEqualTo(10);
      assertThat(context.getBean(GarminChatProperties.class).maxQueryDays()).isEqualTo(31);
    });
  }

  @Test
  void configuredOllamaClientSendsToolDefinitionsAndReturnsTheFollowupAnswer() {
    String baseUrl = "http://synthetic-ollama.invalid";
    var builder = RestClient.builder();
    var server = MockRestServiceServer.bindTo(builder).build();
    var api = OllamaApi.builder().baseUrl(baseUrl).restClientBuilder(builder).build();
    var summary = mock(GarminDailySummaryRepository.class);
    var date = LocalDate.of(2026, 1, 1);
    when(summary.findMovementByPeriod(123L, date, date)).thenReturn(List.of());

    server.expect(requestTo(baseUrl + "/api/chat"))
        .andExpect(jsonPath("$.tools.length()").value(7))
        .andExpect(jsonPath("$.format").doesNotExist())
        .andExpect(jsonPath("$.messages[1].content").value("Steps on 2026-01-01?"))
        .andRespond(withSuccess("""
            {"message":{"role":"assistant","content":"","tool_calls":[{"id":"movement",
              "function":{"name":"get_movement_data","arguments":{
                "startDate":"2026-01-01","endDate":"2026-01-01"}}}]},
              "done":true,"done_reason":"stop"}
            """, MediaType.APPLICATION_JSON));
    server.expect(requestTo(baseUrl + "/api/chat"))
        .andExpect(jsonPath("$.messages[3].role").value("tool"))
        .andExpect(jsonPath("$.messages[2].tool_calls[0].function.name")
            .value("get_movement_data"))
        .andExpect(jsonPath("$.messages[3].content").value("[]"))
        .andRespond(withSuccess("""
            {"message":{"role":"assistant","content":"No movement readings were recorded."},
              "done":true,"done_reason":"stop"}
            """, MediaType.APPLICATION_JSON));

    runner.withBean(OllamaApi.class, () -> api)
        .withBean("testSessions", SessionService.class, () -> inMemorySessions(),
            bean -> bean.setPrimary(true))
        .withBean("syntheticClock", Clock.class, () -> CLOCK, bean -> bean.setPrimary(true))
        .withBean("syntheticDailySummaryRepository", GarminDailySummaryRepository.class,
            () -> summary, bean -> bean.setPrimary(true))
        .run(context -> {
          assertThat(context).hasNotFailed();
          var chat = new GarminChatServiceImpl(context.getBean(ChatClient.class),
              mock(ConversationService.class));
          assertThat(chat.answer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
              "Steps on 2026-01-01?"))
              .isEqualTo(new ChatAnswer("No movement readings were recorded.", null, null));
          verify(summary).findMovementByPeriod(123L, date, date);
          server.verify();
        });
  }

  @Test
  void runsEachConfiguredAdvisorOncePerApplicableRoundInTheRequiredOrder() throws Exception {
    var configuration = new OllamaChatConfiguration();
    var advisors = new AdvisorConfiguration();
    var sessionAdvisors = advisors.conversationAdvisors(inMemorySessions(), 2048);
    var invocations = new ArrayList<String>();
    var turn = recordingAdvisor(sessionAdvisors.get(0), invocations);
    var memory = recordingAdvisor(sessionAdvisors.get(1), invocations);
    var sleepTools = new GarminSleepTools(mock(GarminSleepService.class));
    var summaryTools = new GarminDailySummaryTools(mock(GarminDailySummaryService.class));
    var budget = recordingAdvisor(advisors.promptBudget(8192, PROPERTIES, sleepTools, summaryTools),
        invocations);
    var model = mock(ChatModel.class);
    when(model.getOptions()).thenReturn(OllamaChatOptions.builder().build());
    when(model.call(any(Prompt.class)))
        .thenReturn(toolCalls(tool("get_movement_data", DATES)), response("No readings."));
    var client = configuration.garminChatClient(ChatClient.builder(model), sleepTools, summaryTools,
        new ClassPathResource("prompts/garmin-tool-chat-system.txt"), PROPERTIES, CLOCK,
        List.<Advisor>of(turn, memory), budget);
    var chat = new GarminChatServiceImpl(client, mock(ConversationService.class));

    assertThat(chat.answer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Steps?").answer())
        .isEqualTo("No readings.");

    assertThat(invocations).containsExactly(turn.getName(), memory.getName(), budget.getName(),
        memory.getName(), budget.getName());
  }

  private static CallAdvisor recordingAdvisor(Advisor advisor, List<String> invocations) {
    var delegate = (CallAdvisor) advisor;
    return new CallAdvisor() {
      @Override
      public String getName() {
        return delegate.getName();
      }

      @Override
      public int getOrder() {
        return delegate.getOrder();
      }

      @Override
      public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        invocations.add(getName());
        return delegate.adviseCall(request, chain);
      }
    };
  }

  @Test
  void bindsTheConfiguredModelTimeoutToTheHttpClient() {
    runner.withPropertyValues("OLLAMA_REQUEST_TIMEOUT=420s").run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context.getBean(HttpClientsProperties.class).getReadTimeout())
          .isEqualTo(Duration.ofSeconds(420));
    });
  }

  @Test
  void bindsTheMaximumQueryRangeFromServerConfiguration() {
    runner.withPropertyValues("GARMIN_CHAT_MAX_QUERY_DAYS=14").run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context.getBean(GarminChatProperties.class).maxQueryDays()).isEqualTo(14);
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "GARMIN_CHAT_PROFILE_ID=0", "GARMIN_CHAT_TIMEZONE=Not/A_Timezone",
      "GARMIN_CHAT_RESPONSE_TOKENS=0",
      "GARMIN_CHAT_MEMORY_TOKENS=0", "GARMIN_CHAT_MAX_QUERY_DAYS=0", "GARMIN_CHAT_MAX_QUERY_DAYS=-1"
  })
  void rejectsInvalidChatConfigurationAtStartup(String override) {
    runner.withPropertyValues(override).run(context -> assertThat(context).hasFailed());
  }
}
