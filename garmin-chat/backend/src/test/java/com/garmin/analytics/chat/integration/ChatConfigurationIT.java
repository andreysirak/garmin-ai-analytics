package com.garmin.analytics.chat.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.GarminChatApplication;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.controller.ChatExceptionHandler;
import com.garmin.analytics.chat.controller.GarminChatController;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.HttpClientsProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ChatConfigurationIT {

  private final ApplicationContextRunner runner = new ApplicationContextRunner()
      .withInitializer(new ConfigDataApplicationContextInitializer())
      .withUserConfiguration(GarminChatApplication.class)
      .withPropertyValues("GARMIN_CHAT_DB_PASSWORD=synthetic-only", "GARMIN_CHAT_PROFILE_ID=123");

  @Test
  void wiresTheActualApplicationAndConfigurationWithoutDatabaseOrOllamaConnections() {
    runner.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(GarminChatController.class);
      assertThat(context).hasSingleBean(ChatExceptionHandler.class);
      assertThat(context).hasSingleBean(GarminChatService.class);
      assertThat(context).hasSingleBean(GarminChatServiceImpl.class);
      assertThat(context).hasSingleBean(ChatModel.class);
      assertThat(context).hasSingleBean(ChatClient.Builder.class);
      assertThat(context).hasSingleBean(ChatClient.class);
      assertThat(context.getBeansOfType(ChatModelExecutor.class))
          .containsOnlyKeys("intentModelExecutor", "explanationModelExecutor");
      assertThat(context).hasSingleBean(ChatModelAvailability.class);
      assertThat(context).hasSingleBean(DailySummaryRepository.class);
      assertThat(context).hasSingleBean(MetricAggregationService.class);
      assertThat(context).hasSingleBean(EvaluatorOptimizer.class);
      assertThat(context.getBean(GarminChatService.class))
          .isSameAs(context.getBean(GarminChatServiceImpl.class));
      assertThat(context).hasSingleBean(PromptBudget.class);
      assertThat(context.getBean(HttpClientsProperties.class).getReadTimeout())
          .isEqualTo(Duration.ofSeconds(300));
      assertThat(context).hasSingleBean(JdkClientHttpRequestFactoryBuilder.class);
      assertThat(context.getBean(ChatExecutionProperties.class).timeout())
          .isEqualTo(Duration.ofSeconds(660));
      assertThat(context.getBean(GarminChatProperties.class).maxQueryDays()).isEqualTo(31);
    });
  }

  @Test
  void bindsTheConfiguredModelTimeoutToTheHttpClient() {
    runner.withPropertyValues("OLLAMA_REQUEST_TIMEOUT=420s").run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context.getBean(HttpClientsProperties.class).getReadTimeout())
          .isEqualTo(Duration.ofSeconds(420));
      assertThat(context.getBean(ChatExecutionProperties.class).timeout())
          .isEqualTo(Duration.ofSeconds(660));
    });
  }

  @Test
  void bindsTheExecutionTimeoutIndependentlyOfTheHttpClient() {
    runner.withPropertyValues("GARMIN_CHAT_EXECUTION_TIMEOUT=12m").run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context.getBean(ChatExecutionProperties.class).timeout())
          .isEqualTo(Duration.ofMinutes(12));
      assertThat(context.getBean(HttpClientsProperties.class).getReadTimeout())
          .isEqualTo(Duration.ofSeconds(300));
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
      "GARMIN_CHAT_RESPONSE_TOKENS=0", "GARMIN_CHAT_RESPONSE_TOKENS=8192",
      "GARMIN_CHAT_MAX_QUERY_DAYS=0", "GARMIN_CHAT_MAX_QUERY_DAYS=-1",
      "GARMIN_CHAT_EXECUTION_TIMEOUT=0s", "GARMIN_CHAT_EXECUTION_TIMEOUT=-1s",
      "OLLAMA_REQUEST_TIMEOUT=0s"
  })
  void rejectsInvalidChatConfigurationAtStartup(String override) {
    runner.withPropertyValues(override).run(context -> assertThat(context).hasFailed());
  }
}
