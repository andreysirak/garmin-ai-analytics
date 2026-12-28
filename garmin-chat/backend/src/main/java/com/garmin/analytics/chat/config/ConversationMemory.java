package com.garmin.analytics.chat.config;

import java.util.List;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TokenCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ConversationMemory {
  private final List<Advisor> advisors;

  public ConversationMemory(SessionService sessions,
      @Value("${garmin.history.memory-tokens}") int tokens) {
    advisors = SessionAdvisors.builder(sessions)
        .compaction(TokenCountTrigger.builder().threshold(tokens).build(),
            WindowCompactionStrategy.builder().tokenBudget(tokens).build())
        .build();
  }

  public List<Advisor> advisors() {
    return advisors;
  }

  // The existing single-question evaluation API must never retain or select browser data.
  public List<Advisor> isolatedAdvisors() {
    var temporary = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build()).build();
    return SessionAdvisors.builder(temporary).build();
  }
}
