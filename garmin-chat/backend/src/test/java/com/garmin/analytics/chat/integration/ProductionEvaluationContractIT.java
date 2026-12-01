package com.garmin.analytics.chat.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.ChatModelAvailability;
import com.garmin.analytics.chat.ai.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.EvidenceExplainer;
import com.garmin.analytics.chat.ai.SpringAiChatTurns;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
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
      prompt("garmin-chat-system"), prompt("period-selection-rules"), prompt("garmin-routing-system"),
      prompt("garmin-answer-instructions"));

  ProductionEvaluationContractIT() throws Exception {}

  @Test
  void productionPromptsMatchFrozenTemplatesAndRoutingSchema() throws Exception {
    var fixture = Path.of("../../ai-evaluation-framework/src/main/resources/dataset/v1/prompts.json");
    try (var input = Files.newInputStream(fixture)) {
      var frozen = JSON.readTree(input);
      var route = prompts.routing("Total steps yesterday?", REFERENCE);
      assertThat(route.getSystemMessage().getText())
          .isEqualTo(frozen.get("routing_system").asText()
              .replace("${reference_date}", REFERENCE.toString())
              .replace("${timezone}", PROPERTIES.timezone().toString())
              .replace("${max_query_days}", Integer.toString(PROPERTIES.maxQueryDays())));
      assertThat(JSON.<JsonNode>valueToTree(((OllamaChatOptions) route.getOptions()).getFormat()))
          .isEqualTo(frozen.get("routing_schema"));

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
    var base = prompts.analysis("Total steps last week?", evidence);
    var runtime = prompts.evaluatedAnalysis("Total steps last week?", evidence,
        List.of("Verified sentence."), "Return all facts.");
    assertThat(runtime.getInstructions().getLast()).isEqualTo(base.getInstructions().getLast());
    assertThat(runtime.getUserMessage()).isEqualTo(base.getUserMessage());
    assertThat(runtime.getSystemMessage().getText())
        .startsWith(base.getSystemMessage().getText())
        .contains("Verified sentence.", "Return all facts.");
    assertThat(((OllamaChatOptions) runtime.getOptions()).getInternalToolExecutionEnabled())
        .isFalse();
  }

  private AnalyticalIntent extract(String text, IntentValidator validator,
      ChatDiagnostics diagnostics) {
    var turns = new SpringAiChatTurns(ChatClient.builder(prompt -> response(text)),
        new ChatModelTurnAdvisor(PROPERTIES, diagnostics));
    var budget = new PromptBudget(PROPERTIES);
    var extractor = new IntentExtractor(turns, () -> ChatModelAvailability.Status.AVAILABLE,
        prompts, budget, JSON);
    var completion = new ChatCompletion();
    var optimizer = new EvaluatorOptimizer(extractor, validator,
        new EvidenceExplainer(turns, prompts, budget), completion);
    return executor().execute(context -> optimizer.extractValidatedIntent("Routing replay", context));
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
