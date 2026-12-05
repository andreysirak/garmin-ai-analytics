package com.garmin.analytics.chat.support;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentRefinement;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.garmin.EvidenceValidator;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.DailySummary;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import com.garmin.analytics.chat.service.impl.GarminChatServiceImpl;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.core.io.ClassPathResource;

public final class ChatTestSupport {

  public static final String TOOL_NAME = "aggregate_garmin_metrics";
  public static final String WEEK = arguments("[\"totalSteps\"]", "SUM",
      "{\"type\":\"LAST_WEEK\",\"startDate\":\"\",\"endDate\":\"\",\"days\":0}");
  public static final String LAST_SEVEN = """
      {"type":"LAST_N_DAYS","startDate":"","endDate":"","days":7}
      """;
  public static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneOffset.UTC);
  public static final GarminChatProperties PROPERTIES = new GarminChatProperties(
      123L, ZoneId.of("Europe/Oslo"), 8192, 1024, 31);
  public static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

  private ChatTestSupport() {}

  public static GarminChatService service(DailySummaryRepository repository, ChatModel model)
      throws IOException {
    return service(repository, model, () -> ChatModelAvailability.Status.AVAILABLE,
        PROPERTIES, Duration.ofSeconds(10));
  }

  public static GarminChatService service(DailySummaryRepository repository, ChatModel model,
      java.util.function.Function<Prompt, ChatResponse> judge) throws IOException {
    return service(repository, model, () -> ChatModelAvailability.Status.AVAILABLE,
        PROPERTIES, Duration.ofSeconds(10), judge);
  }

  public static GarminChatService service(DailySummaryRepository repository, ChatModel model,
      ChatModelAvailability availability, GarminChatProperties properties, Duration timeout)
      throws IOException {
    return service(repository, model, availability, properties, timeout,
        prompt -> response("{\"evaluation\":\"PASS\",\"feedback\":\"\"}"));
  }

  /** Existing generation fixtures receive a passing synthetic verdict; targeted tests
   *  override the judge to exercise revisions, rejection and fallback. */
  public static GarminChatService service(DailySummaryRepository repository, ChatModel model,
      ChatModelAvailability availability, GarminChatProperties properties, Duration timeout,
      java.util.function.Function<Prompt, ChatResponse> judge) throws IOException {
    ChatModel fixtureModel = prompt -> isQualityRequest(prompt)
        ? judge.apply(prompt) : model.call(prompt);
    var budget = new PromptBudget(properties);
    var prompts = new GarminChatPromptFactory(properties,
        new ClassPathResource("prompts/garmin-chat-system.txt"),
        new ClassPathResource("prompts/period-selection-rules.txt"),
        new ClassPathResource("prompts/garmin-intent-extraction-system.txt"),
        new ClassPathResource("prompts/garmin-answer-instructions.txt"));
    var diagnostics = new ChatDiagnostics(JSON);
    var configuration = new OllamaChatConfiguration();
    var chatClient = configuration.garminChatClient(ChatClient.builder(fixtureModel),
        new ChatModelTurnAdvisor(properties, diagnostics));
    var completion = new ChatCompletion(diagnostics);
    var intentModelExecutor = configuration.intentModelExecutor(chatClient, properties, budget);
    var extractor = new IntentExtractor(intentModelExecutor, availability, prompts, JSON);
    var validator = new IntentValidator(properties, CLOCK);
    var explanationModelExecutor =
        configuration.explanationModelExecutor(chatClient, properties, budget);
    var explainer = new EvidenceExplainer(explanationModelExecutor, prompts);
    var evaluator = new EvaluatorOptimizer(explanationModelExecutor, prompts, JSON, explainer);
    return new GarminChatServiceImpl(new ChatExecutionProperties(timeout),
        extractor, validator, new IntentRefinement(extractor, validator),
        new MetricAggregationService(repository, diagnostics), new EvidenceValidator(diagnostics),
        explainer, evaluator, completion);
  }

  public static String verifiedExplanation(Prompt prompt) {
    try {
      // The outbound evidence includes derived coverage properties in addition to record fields.
      QueryEvidence evidence = JSON.readerFor(QueryEvidence.class)
          .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .readValue(toolEvidence(prompt));
      return verifiedExplanation(evidence);
    } catch (IOException failure) {
      throw new AssertionError("Missing verified evidence", failure);
    }
  }

  public static String verifiedExplanation(QueryEvidence evidence) {
    return evidence.metrics().stream().map(metric -> {
      var coverage = metric.coverage();
      var name = QueryIntent.Metric.fromField(metric.metric()).orElseThrow().meaning();
      var operation = switch (evidence.aggregation()) {
        case SUM -> coverage.complete() ? "Total" : "Partial total";
        case AVG -> "Average";
        case MIN -> "Minimum";
        case MAX -> "Maximum";
      };
      var reading = metric.value() == null ? "No eligible readings for " + name
          : operation + " for " + name + ": " + metric.value().stripTrailingZeros().toPlainString()
              + " " + metric.unit();
      var exclusions = new ArrayList<String>();
      if (coverage.unconfirmedZeroDays() > 0) {
        exclusions.add(coverage.unconfirmedZeroDays() + " unconfirmed zero-duration readings excluded");
      }
      if (coverage.invalidValueDays() > 0) {
        exclusions.add(coverage.invalidValueDays() + " negative durations excluded");
      }
      return reading + ". Coverage: " + coverage.eligibleDays() + " of "
          + coverage.expectedDays() + " days"
          + (exclusions.isEmpty() ? "" : " (" + String.join(", ", exclusions) + ")") + ".";
    }).collect(Collectors.joining("\n", "", "\nPeriod: "
        + evidence.dateRange().startDate() + " through " + evidence.dateRange().endDate()
        + " (inclusive)."));
  }

  public static ChatModel model(String arguments, Function<Prompt, ChatResponse> answer) {
    return routed(arguments, answer::apply);
  }

  public static ChatModel routed(String selection, ChatModel model) {
    return prompt -> isIntentRequest(prompt) ? response(analyze(selection)) : model.call(prompt);
  }

  public static boolean isQualityRequest(Prompt prompt) {
    return prompt.getSystemMessage() != null
        && prompt.getSystemMessage().getText()
            .contains("You are the evaluator in a bounded evaluator-optimizer workflow.");
  }

  public static boolean isIntentRequest(Prompt prompt) {
    return prompt.getOptions() instanceof OllamaChatOptions options && options.getFormat() != null;
  }

  public static String analyze(String selection) {
    return "{\"outcome\":\"ANALYZE\",\"selection\":" + selection + "}";
  }

  public static String clarify(String target, String question) {
    return JSON.createObjectNode().put("outcome", "CLARIFY").put("target", target)
        .put("question", question).toString();
  }

  public static String unsupported(String reason) {
    return JSON.createObjectNode().put("outcome", "UNSUPPORTED").put("reason", reason).toString();
  }

  public static ChatResponse toolCall(String arguments) {
    return toolCalls(new AssistantMessage.ToolCall("1", "function", TOOL_NAME, arguments));
  }

  public static ChatResponse toolCalls(AssistantMessage.ToolCall... calls) {
    return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
        .content("").toolCalls(Arrays.asList(calls)).build())));
  }

  public static String toolEvidence(Prompt prompt) {
    var text = prompt.getInstructions().getLast().getText();
    return text.substring(text.indexOf('\n') + 1);
  }

  public static ChatResponse response(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }

  public static String arguments(String metrics, String aggregation, String period) {
    return "{\"metrics\":" + metrics + ",\"aggregation\":\"" + aggregation
        + "\",\"period\":" + period + "}";
  }

  public static MetricAggregation result(QueryIntent intent, String value) {
    int days = (int) ChronoUnit.DAYS.between(intent.range().startDate(), intent.range().endDate()) + 1;
    var number = value == null ? null : new BigDecimal(value);
    var coverage = number == null ? new DataCoverage(days, days, 0, 0, 0, 0, 0)
        : new DataCoverage(days, 0, 0, 0, 0, days, number.signum() == 0 ? days : 0);
    var metric = intent.metrics().getFirst();
    return new MetricAggregation(metric, intent.aggregation(),
        number, metric.unit(), intent.range(), coverage);
  }

  /** Service fixtures must only use aggregation. */
  @FunctionalInterface
  public interface AggregationLoader extends DailySummaryRepository {

    @Override
    default List<DailySummary> findSummaries(long profile, LocalDate start, LocalDate end) {
      throw new AssertionError("Chat must use aggregation");
    }
  }
}
