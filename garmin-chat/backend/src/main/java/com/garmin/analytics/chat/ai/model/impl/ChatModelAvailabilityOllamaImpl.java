package com.garmin.analytics.chat.ai.model.impl;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ModelTransport;
import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("ollamaModel")
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "ollama", matchIfMissing = true)
public class ChatModelAvailabilityOllamaImpl implements ChatModelAvailability, HealthIndicator {

  private final OllamaApi ollamaApi;
  private final String modelName;

  public ChatModelAvailabilityOllamaImpl(
      OllamaApi ollamaApi, @Value("${spring.ai.ollama.chat.model}") String modelName) {
    this.ollamaApi = ollamaApi;
    this.modelName = modelName;
  }

  @Override
  public Status status() {
    var shown = ModelTransport.call(
        () -> ollamaApi.showModel(new OllamaApi.ShowModelRequest(modelName)));
    if (shown == null) {
      return Status.UNAVAILABLE;
    }
    var capabilities = shown.capabilities();
    if (capabilities == null || capabilities.isEmpty()) {
      return Status.CAPABILITIES_UNKNOWN;
    }
    return capabilities.contains("completion")
        ? Status.AVAILABLE : Status.TEXT_GENERATION_UNSUPPORTED;
  }

  @Override
  public Health health() {
    var status = healthStatus();
    return (status == Status.AVAILABLE || status == Status.CAPABILITIES_UNKNOWN
        ? Health.up() : Health.down())
        .withDetail("model", modelName)
        .withDetail("initialization", switch (status) {
          case AVAILABLE, CAPABILITIES_UNKNOWN -> "available";
          case UNAVAILABLE -> "initializing or unavailable";
          case TEXT_GENERATION_UNSUPPORTED -> "text generation capability not reported";
        })
        .build();
  }

  private Status healthStatus() {
    try {
      return status();
    } catch (ChatModelUnavailableException | ChatRequestTimeoutException
             | ChatRequestInterruptedException unavailable) {
      return Status.UNAVAILABLE;
    }
  }
}
