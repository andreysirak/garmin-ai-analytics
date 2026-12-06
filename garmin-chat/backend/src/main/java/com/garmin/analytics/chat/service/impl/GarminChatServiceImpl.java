package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private final ChatClient chatClient;
  private final GarminChatProperties properties;
  private final Clock clock;

  public GarminChatServiceImpl(ChatClient garminChatClient,
      GarminChatProperties properties, Clock clock) {
    this.chatClient = garminChatClient;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public ChatAnswer answer(String question) {
    var today = LocalDate.now(clock.withZone(properties.timezone()));
    String answer = chatClient.prompt()
        .system(spec -> spec.param("today", today).param("timezone", properties.timezone())
            .param("maxQueryDays", properties.maxQueryDays()))
        .user(question)
        .call()
        .content();
    return new ChatAnswer(answer, null, null);
  }
}
