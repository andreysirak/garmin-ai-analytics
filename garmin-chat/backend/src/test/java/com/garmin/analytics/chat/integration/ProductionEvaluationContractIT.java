package com.garmin.analytics.chat.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.core.io.ClassPathResource;

/** Optional compatibility check for the production components against the standalone v1 prompts. */
class ProductionEvaluationContractIT {
  private static final LocalDate REFERENCE = LocalDate.of(2026, 11, 19);
  private static final GarminChatProperties PROPERTIES =
      new GarminChatProperties(123L, ZoneId.of("Europe/Oslo"), 32768, 1024, 31);
  private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
      .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private final GarminChatPromptFactory prompts = new GarminChatPromptFactory(PROPERTIES,
      prompt("garmin-chat-system"), prompt("period-selection-rules"), prompt("garmin-intent-extraction-system"),
      prompt("garmin-answer-instructions"));

  ProductionEvaluationContractIT() throws Exception {}

  @Test
  void productionPromptsMatchFrozenTemplatesAndIntentOutputSchema() throws Exception {
    var fixture = Path.of("../../ai-evaluation-framework/src/main/resources/dataset/v1/prompts.json");
    try (var input = Files.newInputStream(fixture)) {
      var frozen = JSON.readTree(input);
      var intentPrompt = prompts.intentExtraction("Total steps yesterday?", REFERENCE);
      assertThat(intentPrompt.getSystemMessage().getText())
          .isEqualTo(frozen.get("routing_system").asText()
              .replace("${reference_date}", REFERENCE.toString())
              .replace("${timezone}", PROPERTIES.timezone().toString())
              .replace("${max_query_days}", Integer.toString(PROPERTIES.maxQueryDays())));
      var configuration = new OllamaChatConfiguration();
      var chatClient = client(configuration, prompt -> {
        var options = (OllamaChatOptions) prompt.getOptions();
        assertThat(JSON.<JsonNode>valueToTree(options.getFormat()))
            .isEqualTo(frozen.get("routing_schema"));
        assertThat(options.getInternalToolExecutionEnabled()).isFalse();
        return response("synthetic");
      }, new ChatDiagnostics(JSON));
      var modelExecutor = configuration.intentModelExecutor(
          chatClient, PROPERTIES, new PromptBudget(PROPERTIES));
      executor().execute(context -> modelExecutor.call(intentPrompt, context));

      var evidence = JSON.readValue("""
          {"aggregation":"SUM","dateRange":{"startDate":"2026-11-09","endDate":"2026-11-15"},
           "metrics":[{"metric":"totalSteps","value":null,"unit":"steps","coverage":{
           "expectedDays":7,"missingSummaryDays":7,"missingMetricDays":0,"nullMetricDays":0,
           "invalidTypeDays":0,"daysWithData":0,"zeroDays":0}}]}
          """, QueryEvidence.class);
      var explanation = prompts.analysis("Total steps last week?", evidence);
      assertThat(explanation.getInstructions().getFirst().getText())
          .isEqualTo(frozen.get("explanation_system").asText());
      var prefix = frozen.get("evidence_prefix").asText();
      var content = explanation.getInstructions().getLast().getText();
      assertThat(content).startsWith(prefix);
      var rendered = JSON.readTree(content.substring(prefix.length()));
      assertThat(rendered.at("/metrics/0/value").isNull()).isTrue();
      assertThat(rendered.at("/metrics/0/coverage/missingDays").asInt()).isEqualTo(7);
      assertThat(rendered.at("/dateRange/startDate").asText()).isEqualTo("2026-11-09");
    }
  }

  @Test
  void productionIntentUsesAdvisorParserCalendarAndCatalogWithoutReadingData() {
    var diagnostics = new ChatDiagnostics(JSON);
    var clock = Clock.fixed(REFERENCE.atStartOfDay(PROPERTIES.timezone()).toInstant(),
        ZoneOffset.UTC);
    var validator = new IntentValidator(PROPERTIES, clock);
    String rolling = """
        {"route":"ANALYZE","selection":{"metrics":["totalSteps"],"aggregation":"SUM",
         "period":{"type":"LAST_N_DAYS","days":7}}}
        """;
    var analysis = (AnalyticalIntent.Analyze) extract(rolling, validator, diagnostics);
    assertThat(analysis.query()).isInstanceOf(QueryIntent.class);
    var range = analysis.query().range();
    assertThat(range.startDate()).isEqualTo(LocalDate.of(2026, 11, 12));
    assertThat(range.endDate()).isEqualTo(LocalDate.of(2026, 11, 18));
    for (String invalid : List.of("{\"route\":\"CLARIFY\",\"route\":\"ANALYZE\"}",
        "{\"route\":\"CLARIFY\",\"target\":\"METRIC\",\"question\":42}",
        "{\"route\":\"CLARIFY\",\"target\":\"METRIC\",\"question\":false}",
        rolling.replace("totalSteps", "restingHeartRate"), rolling.replace("days\":7", "days\":32"),
        rolling.replace("ANALYZE", "TREND"),
        rolling.replace("\"metrics\":", "\"operation\":\"TREND\",\"metrics\":"),
        rolling.replace("\"metrics\":", "\"@class\":\"TrendRequest\",\"metrics\":"),
        rolling.replace("\"metrics\":", "\"profileId\":987,\"metrics\":"))) {
      assertThatThrownBy(() -> extract(invalid, validator, diagnostics))
          .isInstanceOf(InvalidAnalyticsRequest.class);
    }
  }

  @Test
  void runtimeConstraintsKeepFrozenEvidenceAndDisableToolExecution() throws Exception {
    var evidence = JSON.readValue("""
        {"aggregation":"SUM","dateRange":{"startDate":"2026-11-09","endDate":"2026-11-15"},
         "metrics":[{"metric":"totalSteps","value":12,"unit":"steps",
         "coverage":{"expectedDays":7,"missingSummaryDays":0,"missingMetricDays":0,"nullMetricDays":0,
         "invalidTypeDays":0,"daysWithData":7,"zeroDays":0}}]}
        """, QueryEvidence.class);
    var question = "Total steps last week?";
    var base = prompts.analysis(question, evidence);
    var initial = prompts.initialExplanation(question, evidence);
    var revision = prompts.reviseExplanation(question, evidence, "Return all facts.");
    var initialSystem = base.getSystemMessage().getText() + "\n" + """
        Report each requested metric with its calculation, exact value and unit, or say it has no
        numeric readings. State the number of days with data out of the expected days for each metric.
        Label incomplete totals as partial. State the verified period using ISO dates or its exact
        relative name. Use short factual sentences. Avoid introductions, advice and inferences.
        For example, say “Your average resting heart rate was [value] bpm [period], with data
        available for [observed] of [expected] days.” Replace the placeholders with evidence.
        For steps averages, “You averaged [value] steps per day [period]” also works.
        """;
    assertThat(initial.getInstructions()).containsExactly(new SystemMessage(initialSystem),
        base.getUserMessage(), base.getInstructions().getLast());
    assertThat(revision.getInstructions()).containsExactly(
        new SystemMessage(initialSystem + "\nExplanation evaluation feedback: Return all facts."),
        base.getUserMessage(), base.getInstructions().getLast());

    var configuration = new OllamaChatConfiguration();
    var chatClient = client(configuration, prompt -> {
      var options = (OllamaChatOptions) prompt.getOptions();
      assertThat(options.getInternalToolExecutionEnabled()).isFalse();
      assertThat(options.getFormat()).isNull();
      assertThat(options.getNumPredict()).isEqualTo(PROPERTIES.responseTokens());
      return response("synthetic");
    }, new ChatDiagnostics(JSON));
    var modelExecutor = configuration.explanationModelExecutor(
        chatClient, PROPERTIES, new PromptBudget(PROPERTIES));
    for (var runtime : List.of(initial, revision)) {
      executor().execute(context -> modelExecutor.call(runtime, context));
    }
  }

  private AnalyticalIntent extract(String text, IntentValidator validator,
      ChatDiagnostics diagnostics) {
    var configuration = new OllamaChatConfiguration();
    var chatClient = client(configuration, prompt -> response(text), diagnostics);
    var modelExecutor = configuration.intentModelExecutor(
        chatClient, PROPERTIES, new PromptBudget(PROPERTIES));
    var extractor = new IntentExtractor(modelExecutor,
        () -> ChatModelAvailability.Status.AVAILABLE, prompts, JSON);
    var referenceDate = validator.referenceDate();
    return executor().execute(context ->
        validator.validate(extractor.extract("Routing replay", referenceDate, context), referenceDate));
  }

  private static ChatClient client(OllamaChatConfiguration configuration, ChatModel chatModel,
      ChatDiagnostics diagnostics) {
    return configuration.garminChatClient(ChatClient.builder(chatModel),
        new ChatModelTurnAdvisor(PROPERTIES, diagnostics));
  }

  private static ChatResponse response(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }

  private static ChatRequestExecutor executor() {
    return new ChatRequestExecutor(new ChatExecutionProperties(Duration.ofSeconds(10)));
  }

  private static ClassPathResource prompt(String name) {
    return new ClassPathResource("prompts/" + name + ".txt");
  }
}
