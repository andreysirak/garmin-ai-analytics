package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ModelTransport;
import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.Clock;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private static final Logger log = LoggerFactory.getLogger(GarminChatServiceImpl.class);

  private final ChatClient chatClient;
  private final ChatModelAvailability modelAvailability;
  private final GarminChatProperties properties;
  private final Clock clock;

  public GarminChatServiceImpl(ChatClient garminChatClient, ChatModelAvailability modelAvailability,
      GarminChatProperties properties, Clock clock) {
    this.chatClient = garminChatClient;
    this.modelAvailability = modelAvailability;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public ChatAnswer answer(String question) {
    try {
      modelAvailability.requireAvailable();
      var today = LocalDate.now(clock.withZone(properties.timezone()));
      var response = ModelTransport.call(() -> chatClient.prompt()
          .system(spec -> spec.param("today", today).param("timezone", properties.timezone())
              .param("maxQueryDays", properties.maxQueryDays()))
          .user(question)
          .call().chatResponse());
      var generation = response == null ? null : response.getResult();
      if (generation == null || response.hasToolCalls()) {
        throw new ChatModelUnavailableException(null);
      }

      String answer = generation.getOutput().getText();
      String finishReason = generation.getMetadata().getFinishReason();
      if (answer == null || answer.isBlank() || "length".equalsIgnoreCase(finishReason)
          || ToolCallLimitExceededException.FINISH_REASON.equals(finishReason)) {
        throw new ChatModelUnavailableException(null);
      }
      return new ChatAnswer(answer, null, null);
    } catch (RuntimeException failure) {
      log.warn("chat_failed error_type={}", failure.getClass().getSimpleName());
      throw failure;
    }
  }
}
