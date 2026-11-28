package com.garmin.analytics.chat.ai.routing;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.garmin.analytics.chat.ai.ChatModelAvailability;
import com.garmin.analytics.chat.ai.SpringAiChatTurns;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.GarminScalarAggregation;
import com.garmin.analytics.chat.execution.ChatDeadline;
import com.garmin.analytics.chat.model.AnalyticsSelection;
import com.garmin.analytics.chat.model.QueryIntent;
import java.io.IOException;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

@Component
public class GarminRequestRouter implements QuestionRouter {

  private static final Logger log = LoggerFactory.getLogger(GarminRequestRouter.class);
  private final SpringAiChatTurns model;
  private final ChatModelAvailability modelAvailability;
  private final RoutingDecisionValidator validator;
  private final ObjectReader reader;
  private final GarminScalarAggregation scalar;
  private final GarminChatPromptFactory prompts;
  private final PromptBudget budget;

  public GarminRequestRouter(SpringAiChatTurns model, ChatModelAvailability modelAvailability,
      RoutingDecisionValidator validator, GarminScalarAggregation scalar,
      GarminChatPromptFactory prompts, PromptBudget budget, ObjectMapper mapper) {
    this.model = model;
    this.modelAvailability = modelAvailability;
    this.validator = validator;
    this.scalar = scalar;
    this.prompts = prompts;
    this.budget = budget;
    this.reader = strictReader(mapper);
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
    return strict.readerFor(RoutingOutput.class)
        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  }

  @Override
  public RoutingDecision route(String question, ChatDeadline deadline) {
    var referenceDate = scalar.referenceDate();
    var prompt = prompts.routing(question, referenceDate);
    if (!budget.fits(prompt)) {
      throw new InvalidAnalyticsRequest("Your question is too long for the model context. "
          + "Please shorten it and specify a metric, calculation and clear period.");
    }
    deadline.check();
    return routeWithinBudget(prompt, referenceDate, deadline);
  }

  private RoutingDecision routeWithinBudget(Prompt prompt, LocalDate referenceDate,
      ChatDeadline deadline) {
    long started = System.nanoTime();
    String route = "unknown";
    String outcome = "failed";
    try {
      modelAvailability.requireAvailable();
      var response = model.call(prompt, deadline);
      outcome = "malformed_output";
      var output = decode(response);
      route = output.route().name();
      outcome = "inconsistent_decision";
      validator.validateShape(output);
      if (output.route() == RoutingOutput.Route.ANALYZE) {
        outcome = "invalid_analytics_arguments";
      }
      var decision = toDecision(output, referenceDate);
      outcome = "accepted";
      log.info("chat_route_selected route={}", decision.getClass().getSimpleName());
      return decision;
    } finally {
      log.info("chat_routing route={} outcome={} elapsed_ms={}", route, outcome,
          (System.nanoTime() - started) / 1_000_000);
    }
  }

  private RoutingDecision toDecision(RoutingOutput output, LocalDate referenceDate) {
    return switch (output.route()) {
      case ANALYZE ->
          new RoutingDecision.Analyze(validateSelection(output.selection(), referenceDate));
      case CLARIFY -> new RoutingDecision.Clarify(output.question().strip());
      case UNSUPPORTED -> new RoutingDecision.Unsupported(output.reason());
    };
  }

  private QueryIntent validateSelection(AnalyticsSelection selection, LocalDate referenceDate) {
    try {
      return scalar.validateRequest(selection.metrics(), selection.aggregation(), selection.period(),
          referenceDate);
    } catch (InvalidAnalyticsRequest invalid) {
      log.info("chat_routing_validation_rejected reason={}", invalid.getMessage());
      throw new InvalidAnalyticsRequest("The model selected an invalid analysis. "
          + "Please try rephrasing your question.", invalid);
    }
  }

  private RoutingOutput decode(ChatResponse response) {
    var result = response.getResult();
    if (response.hasToolCalls()
        || "length".equalsIgnoreCase(result.getMetadata().getFinishReason())) {
      throw invalidOutput();
    }
    return parse(result.getOutput().getText());
  }

  private RoutingOutput parse(String content) {
    try {
      // Checking duplicates requires reading a tree before mapping to the typed DTO.
      if (content != null && !content.isBlank()) {
        RoutingOutput output = reader.readValue(reader.readTree(content));
        if (output != null && output.route() != null) {
          return output;
        }
      }
    } catch (IOException | IllegalArgumentException malformed) {
      // Only application-authored guidance leaves the routing boundary.
    }
    throw invalidOutput();
  }

  private InvalidAnalyticsRequest invalidOutput() {
    return new InvalidAnalyticsRequest("The model did not return a valid routing response. "
        + "Please try again.");
  }
}
