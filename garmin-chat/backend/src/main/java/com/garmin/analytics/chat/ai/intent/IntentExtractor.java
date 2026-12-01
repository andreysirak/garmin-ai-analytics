package com.garmin.analytics.chat.ai.intent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class IntentExtractor {

  private final ChatModelExecutor chatModelExecutor;
  private final ChatModelAvailability chatModelAvailability;
  private final GarminChatPromptFactory garminChatPromptFactory;
  private final ObjectReader objectReader;

  public IntentExtractor(@Qualifier("intentModelExecutor") ChatModelExecutor chatModelExecutor,
      ChatModelAvailability chatModelAvailability, GarminChatPromptFactory garminChatPromptFactory,
      ObjectMapper objectMapper) {
    this.chatModelExecutor = chatModelExecutor;
    this.chatModelAvailability = chatModelAvailability;
    this.garminChatPromptFactory = garminChatPromptFactory;
    this.objectReader = strictReader(objectMapper);
  }

  public IntentOutput extract(String question, LocalDate referenceDate,
      ChatExecutionContext executionContext) {
    var prompt = garminChatPromptFactory.intentExtraction(question, referenceDate);
    if (!chatModelExecutor.fits(prompt)) {
      throw new InvalidAnalyticsRequest("Your question is too long for the model context. "
          + "Please shorten it and specify a metric, calculation and clear period.");
    }
    executionContext.check();
    chatModelAvailability.requireAvailable();
    return decode(chatModelExecutor.call(prompt, executionContext));
  }

  /** An empty result means the full repair prompt would exceed the model context. */
  public Optional<IntentOutput> revise(String question, LocalDate referenceDate, String feedback,
      ChatExecutionContext executionContext) {
    var prompt = garminChatPromptFactory.reviseIntent(question, referenceDate, feedback);
    if (!chatModelExecutor.fits(prompt)) {
      return Optional.empty();
    }
    return Optional.of(decode(chatModelExecutor.call(prompt, executionContext)));
  }

  private static ObjectReader strictReader(ObjectMapper mapper) {
    var strict = mapper.copy();
    strict.setConfig(
        strict.getDeserializationConfig().without(MapperFeature.ALLOW_COERCION_OF_SCALARS));
    // Jackson's scalar flag alone still coerces numeric and boolean tokens into text.
    strict.coercionConfigFor(LogicalType.Textual)
        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
        .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
    return strict.readerFor(IntentOutput.class)
        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  }

  private IntentOutput decode(ChatModelExecutor.Result result) {
    if (result.toolCall() || result.truncated()) {
      throw malformedOutput(null);
    }
    return parse(result.text());
  }

  private IntentOutput parse(String content) {
    if (content == null || content.isBlank()) {
      throw malformedOutput(null);
    }
    try {
      // Checking duplicates requires reading a tree before binding to the typed DTO.
      IntentOutput output = objectReader.readValue(objectReader.readTree(content));
      if (output != null && output.outcome() != null) {
        return output;
      }
    } catch (IOException | IllegalArgumentException malformed) {
      throw malformedOutput(malformed);
    }
    throw malformedOutput(null);
  }

  private InvalidAnalyticsRequest malformedOutput(Throwable cause) {
    return new InvalidAnalyticsRequest("The model did not return a valid routing response. "
        + "Please try again.", cause);
  }
}
