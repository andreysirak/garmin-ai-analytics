package com.garmin.analytics.chat.config;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "ollama", matchIfMissing = true)
public class OllamaChatConfiguration {

  @Bean
  public ChatClient garminChatClient(ChatClient.Builder chatClientBuilder,
      GarminSleepTools sleepTools,
      GarminDailySummaryTools dailySummaryTools,
      @Value("classpath:prompts/garmin-tool-chat-system.txt") Resource systemPrompt,
      @Value("${spring.ai.ollama.chat.num-ctx}") int contextLength,
      GarminChatProperties properties) {
    var tools = ToolCallbacks.from(sleepTools, dailySummaryTools);
    return chatClientBuilder.defaultSystem(systemPrompt)
        .defaultTools((Object[]) tools)
        .defaultAdvisors(new PromptBudget(contextLength, properties.responseTokens(), tools))
        .build();
  }

  @Bean
  public ToolExecutionExceptionProcessor garminToolExecutionExceptionProcessor() {
    return failure -> {
      if (failure.getCause() instanceof InvalidAnalyticsRequest invalid) {
        return invalid.getMessage();
      }
      if (failure.getCause() instanceof JacksonException) {
        return "Provide valid startDate and endDate values as YYYY-MM-DD.";
      }
      if (failure.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw failure;
    };
  }
}
