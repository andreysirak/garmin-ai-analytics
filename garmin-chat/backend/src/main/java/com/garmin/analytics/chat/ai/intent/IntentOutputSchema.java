package com.garmin.analytics.chat.ai.intent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.garmin.analytics.chat.ai.intent.IntentOutput.Outcome;
import com.garmin.analytics.chat.model.PeriodSelection.Type;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.util.List;
import java.util.Map;
import org.springframework.ai.converter.BeanOutputConverter;

/** Describes disjoint intent shapes for native structured output. */
public final class IntentOutputSchema {

  private IntentOutputSchema() {}

  public static Map<String, Object> generate() {
    return new BeanOutputConverter<>(IntentOutput.class) {
      @Override
      protected void postProcessSchema(JsonNode generated) {
        var schema = (ObjectNode) generated;
        var fields = schema.remove("properties");
        constrainSelection((ObjectNode) fields.get("selection"));
        schema.remove(List.of("type", "required", "additionalProperties"));
        var alternatives = schema.putArray("anyOf");
        addBranch(alternatives.addObject(), fields, Outcome.CLARIFY, "target", "question");
        addBranch(alternatives.addObject(), fields, Outcome.UNSUPPORTED, "reason");
        addBranch(alternatives.addObject(), fields, Outcome.ANALYZE, "selection");
      }
    }.getJsonSchemaMap();
  }

  private static void constrainSelection(ObjectNode selection) {
    var properties = (ObjectNode) selection.get("properties");
    var metrics = (ObjectNode) properties.get("metrics");
    metrics.put("minItems", 1);
    metrics.put("maxItems", Metric.values().length);
    metrics.put("uniqueItems", true);
    var names = ((ObjectNode) metrics.get("items")).putArray("enum");
    for (var metric : Metric.values()) {
      names.add(metric.field());
    }
    var periods = properties.putObject("period").putArray("anyOf");
    for (var type : Type.values()) {
      var branch = periods.addObject();
      branch.put("type", "object");
      branch.put("additionalProperties", false);
      var fields = branch.putObject("properties");
      fields.putObject("type").put("const", type.name());
      var required = branch.putArray("required").add("type");
      switch (type) {
        case EXPLICIT -> {
          fields.putObject("startDate").put("type", "string")
              .put("pattern", "^\\d{4}-\\d{2}-\\d{2}$");
          fields.putObject("endDate").put("type", "string")
              .put("pattern", "^\\d{4}-\\d{2}-\\d{2}$");
          required.add("startDate").add("endDate");
        }
        case LAST_N_DAYS -> {
          fields.putObject("days").put("type", "integer").put("minimum", 1);
          required.add("days");
        }
        default -> { /* Named periods need no generated dates or day count. */ }
      }
    }
  }

  private static void addBranch(ObjectNode branch, JsonNode fields, Outcome outcome,
      String... branchFields) {
    branch.put("type", "object");
    branch.put("additionalProperties", false);
    var properties = branch.putObject("properties");
    properties.putObject("outcome").put("type", "string").putArray("enum").add(outcome.name());
    var required = branch.putArray("required").add("outcome");
    for (String field : branchFields) {
      properties.set(field, fields.get(field));
      required.add(field);
    }
  }
}
