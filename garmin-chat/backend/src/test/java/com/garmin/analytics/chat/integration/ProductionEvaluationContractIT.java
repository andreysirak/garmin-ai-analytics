package com.garmin.analytics.chat.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.ChatModelAvailability;
import com.garmin.analytics.chat.ai.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.EvidenceExplanation;
import com.garmin.analytics.chat.ai.SpringAiChatTurns;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.ai.routing.GarminRequestRouter;
import com.garmin.analytics.chat.ai.routing.RoutingDecision;
import com.garmin.analytics.chat.ai.routing.RoutingDecisionValidator;
import com.garmin.analytics.chat.analytics.AnalysisDispatcher;
import com.garmin.analytics.chat.analytics.AnalysisEvidence;
import com.garmin.analytics.chat.analytics.AnalysisHandler;
import com.garmin.analytics.chat.analytics.AnalysisRequest;
import com.garmin.analytics.chat.analytics.AnalysisResult;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.GarminScalarAggregation;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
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
  void productionRouterUsesAdvisorParserCalendarAndCatalogWithoutReadingData() {
    var repository = mock(DailySummaryRepository.class);
    var diagnostics = new ChatDiagnostics(JSON);
    var clock = Clock.fixed(REFERENCE.atStartOfDay(PROPERTIES.timezone()).toInstant(),
        ZoneOffset.UTC);
    var analytics = new GarminScalarAggregation(repository, PROPERTIES, clock, diagnostics);
    String rolling = """
        {"route":"ANALYZE","selection":{"metrics":["totalSteps"],"aggregation":"SUM",
         "period":{"type":"LAST_N_DAYS","days":7}}}
        """;
    var analysis = (RoutingDecision.Analyze) route(rolling, analytics, diagnostics);
    assertThat(analysis.request()).isInstanceOf(QueryIntent.class);
    var range = ((QueryIntent) analysis.request()).range();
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
      assertThatThrownBy(() -> route(invalid, analytics, diagnostics))
          .isInstanceOf(InvalidAnalyticsRequest.class);
    }
    verifyNoInteractions(repository);
  }

  @Test
  void serviceDispatchesAnotherTypedRequestAndExplainsItsOwnEvidenceShape() {
    var request = new ExampleRequest("verified");
    var handler = new AnalysisHandler<ExampleRequest>() {
      @Override
      public Class<ExampleRequest> requestType() {
        return ExampleRequest.class;
      }

      @Override
      public AnalysisResult<ExampleEvidence> execute(ExampleRequest input) {
        assertThat(input).isSameAs(request);
        return new AnalysisResult<>(new ExampleEvidence(input.fact()), null, null);
      }
    };
    ChatModel model = prompt -> {
      assertThat(prompt.getInstructions().getLast().getText())
          .isEqualTo("Verified Garmin evidence (JSON):\n{\"fact\":\"verified\"}");
      return response("Verified.");
    };
    var turns = new SpringAiChatTurns(ChatClient.builder(model),
        new ChatModelTurnAdvisor(PROPERTIES, new ChatDiagnostics(JSON)));
    var completion = new ChatCompletion();
    var service = new GarminChatServiceImpl(executor(),
        (question, deadline) -> new RoutingDecision.Analyze(request),
        new AnalysisDispatcher(List.of(handler)),
        new EvidenceExplanation(turns, prompts, new PromptBudget(PROPERTIES), completion),
        completion);

    var answer = service.answer("Test another evidence shape");
    assertThat(answer.answer()).isEqualTo("Verified.");
    assertThat(answer.startDate()).isNull();
    assertThat(answer.endDate()).isNull();
  }

  private RoutingDecision route(String text, GarminScalarAggregation analytics,
      ChatDiagnostics diagnostics) {
    var turns = new SpringAiChatTurns(ChatClient.builder(prompt -> response(text)),
        new ChatModelTurnAdvisor(PROPERTIES, diagnostics));
    var router = new GarminRequestRouter(turns, () -> ChatModelAvailability.Status.AVAILABLE,
        new RoutingDecisionValidator(), analytics, prompts, new PromptBudget(PROPERTIES), JSON);
    return executor().execute(deadline -> router.route("Routing replay", deadline));
  }

  private static ChatResponse response(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }

  private static ChatRequestExecutor executor() {
    return new ChatRequestExecutor(new ChatExecutionProperties(Duration.ofSeconds(10)));
  }

  private record ExampleRequest(String fact) implements AnalysisRequest {}

  private record ExampleEvidence(String fact) implements AnalysisEvidence {}

  private static ClassPathResource prompt(String name) {
    return new ClassPathResource("prompts/" + name + ".txt");
  }
}
