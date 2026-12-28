package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.CLOCK;
import static com.garmin.analytics.chat.support.ChatTestSupport.YESTERDAY;
import static com.garmin.analytics.chat.support.ChatTestSupport.inMemorySessions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.GarminChatApplication;
import com.garmin.analytics.chat.config.AdvisorConfiguration;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.Movement;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.MovementValue;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.ai.chat.client.ChatClient;

@Tag("live-ollama")
class OllamaToolCallingSmokeIT {

  @Test
  void answersAQuestionUsingSyntheticMovementReadings() {
    var summary = mock(GarminDailySummaryRepository.class);
    var steps = new MovementValue(null, new BigDecimal("4137"), null);
    when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY))
        .thenReturn(List.of(new GarminDailySummarySectionRecord<>(
            YESTERDAY, new Movement(steps, null, null, null))));

    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(GarminChatApplication.class)
        .withPropertyValues("spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
            "GARMIN_CHAT_DB_PASSWORD=synthetic-only", "GARMIN_CHAT_PROFILE_ID=123")
        .withBean("syntheticClock", Clock.class, () -> CLOCK, bean -> bean.setPrimary(true))
        .withBean("syntheticDailySummaryRepository", GarminDailySummaryRepository.class,
            () -> summary, bean -> bean.setPrimary(true))
        .run(context -> {
          assertThat(context).hasNotFailed();
          var chat = new GarminChatServiceImpl(context.getBean(ChatClient.class),
              context.getBean(GarminChatProperties.class), CLOCK, mock(ConversationService.class),
              new AdvisorConfiguration().conversationAdvisors(inMemorySessions(), 2048));
          var answer = chat.answer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
              "How many steps did I take on 2026-11-15?");
          verify(summary).findMovementByPeriod(123L, YESTERDAY, YESTERDAY);
          assertThat(answer.answer().replace(",", "")).contains("4137");
        });
  }
}
