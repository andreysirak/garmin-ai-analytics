package com.garmin.analytics.chat.config;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import java.io.IOException;
import java.nio.charset.Charset;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.template.st.StTemplateRenderer;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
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
      GarminChatProperties properties, Clock clock,
      @Qualifier("conversationAdvisors") List<Advisor> conversationAdvisors,
      @Qualifier("promptBudget") Advisor promptBudget) throws IOException {
    var tools = ToolCallbacks.from(sleepTools, dailySummaryTools);
    var systemTemplate = systemPrompt.getContentAsString(Charset.defaultCharset());
    var renderer = StTemplateRenderer.builder().build();
    return chatClientBuilder.defaultSystem(spec -> spec.text(systemTemplate)
            .param("timezone", properties.timezone())
            .param("maxQueryDays", properties.maxQueryDays()))
        .defaultTemplateRenderer((template, variables) -> {
          if (!template.equals(systemTemplate)) {
            return renderer.apply(template, variables);
          }
          // defaultSystem parameters are captured at startup; today must be resolved per request.
          var parameters = new HashMap<String, Object>(variables);
          parameters.put("today", LocalDate.now(clock.withZone(properties.timezone())));
          return renderer.apply(template, parameters);
        })
        .defaultTools((Object[]) tools)
        .defaultAdvisors(conversationAdvisors)
        .defaultAdvisors(promptBudget)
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
