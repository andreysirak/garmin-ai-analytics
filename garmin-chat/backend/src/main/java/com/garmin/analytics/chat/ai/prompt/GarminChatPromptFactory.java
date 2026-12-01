package com.garmin.analytics.chat.ai.prompt;

import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.util.json.JsonParser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
public class GarminChatPromptFactory {

  private static final String EXPLANATION_GUIDANCE = "\n" + """
      Report each requested metric with its calculation, exact value and unit, or say it has no
      numeric readings. State the number of days with data out of the expected days for each metric.
      Label incomplete totals as partial. State the verified period using ISO dates or its exact
      relative name. Use short factual sentences. Avoid introductions, advice and inferences.
      For example, say “Your average resting heart rate was [value] bpm [period], with data
      available for [observed] of [expected] days.” Replace the placeholders with evidence.
      For steps averages, “You averaged [value] steps per day [period]” also works.
      """;

  private final GarminChatProperties garminChatProperties;
  private final String systemTemplate;
  private final String periodInstructions;
  private final String intentInstructions;
  private final String answerInstructions;
  private final String metricCatalog = Metric.catalog();

  public GarminChatPromptFactory(GarminChatProperties garminChatProperties,
      @Value("classpath:prompts/garmin-chat-system.txt") Resource systemPrompt,
      @Value("classpath:prompts/period-selection-rules.txt") Resource periodRules,
      @Value("classpath:prompts/garmin-intent-extraction-system.txt") Resource intentPrompt,
      @Value("classpath:prompts/garmin-answer-instructions.txt") Resource answerPrompt)
      throws IOException {
    this.garminChatProperties = garminChatProperties;
    this.systemTemplate = systemPrompt.getContentAsString(StandardCharsets.UTF_8);
    this.periodInstructions = periodRules.getContentAsString(StandardCharsets.UTF_8);
    this.intentInstructions = intentPrompt.getContentAsString(StandardCharsets.UTF_8);
    this.answerInstructions = answerPrompt.getContentAsString(StandardCharsets.UTF_8);
  }

  public Prompt intentExtraction(String question, LocalDate referenceDate) {
    var system = intentInstructions + "\nSupported Garmin metrics:\n"
        + metricCatalog + "\n\n"
        + periodInstructions + "\nReference date: " + referenceDate + " (" + garminChatProperties.timezone()
        + "). Maximum period: " + garminChatProperties.maxQueryDays() + " inclusive days.";
    return new Prompt(List.of(new SystemMessage(system), new UserMessage(question)));
  }

  public Prompt reviseIntent(String question, LocalDate referenceDate, String feedback) {
    return addSystemInstructions(intentExtraction(question, referenceDate),
        "\nIntent evaluation feedback: " + feedback
        + " Keep the requested metrics and calculation. Never substitute a different operation.");
  }

  public Prompt analysis(String question, QueryEvidence evidence) {
    var system = systemTemplate.formatted(answerInstructions);
    return new Prompt(List.of(new SystemMessage(system), new UserMessage(question),
        new SystemMessage("Verified Garmin evidence (JSON):\n" + JsonParser.toJson(evidence))));
  }

  public Prompt initialExplanation(String question, QueryEvidence evidence) {
    return addSystemInstructions(analysis(question, evidence), EXPLANATION_GUIDANCE);
  }

  public Prompt reviseExplanation(String question, QueryEvidence evidence, String feedback) {
    return addSystemInstructions(analysis(question, evidence),
        EXPLANATION_GUIDANCE + "\nExplanation evaluation feedback: " + Objects.requireNonNull(feedback));
  }

  private static Prompt addSystemInstructions(Prompt prompt, String instructions) {
    return prompt.augmentSystemMessage(
        system -> new SystemMessage(system.getText() + instructions));
  }
}
