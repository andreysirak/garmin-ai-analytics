package com.garmin.analytics.chat.config;

import com.garmin.analytics.chat.tools.sleep.GarminSleepTools;
import com.garmin.analytics.chat.tools.summary.GarminDailySummaryTools;
import java.util.List;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.compaction.TokenCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AdvisorConfiguration {
  @Bean
  public List<Advisor> conversationAdvisors(SessionService sessions,
      @Value("${garmin.history.memory-tokens}") int tokens) {
    return SessionAdvisors.builder(sessions)
        .compaction(TokenCountTrigger.builder().threshold(tokens).build(),
            WindowCompactionStrategy.builder().tokenBudget(tokens).build())
        .build();
  }

  @Bean
  public Advisor promptBudget(@Value("${spring.ai.ollama.chat.num-ctx}") int contextLength,
      GarminChatProperties properties, GarminSleepTools sleepTools,
      GarminDailySummaryTools dailySummaryTools) {
    return new PromptBudget(contextLength, properties.responseTokens(),
        ToolCallbacks.from(sleepTools, dailySummaryTools), SessionMemoryAdvisor.DEFAULT_ORDER + 1);
  }
}
