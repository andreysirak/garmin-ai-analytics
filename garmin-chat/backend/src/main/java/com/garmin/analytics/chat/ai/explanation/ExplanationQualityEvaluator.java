package com.garmin.analytics.chat.ai.explanation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Qualitative LLM judge for a deterministically verified candidate.
 * This judge does not authorize factual claims: the Java evidence gate runs separately.
 */
@Component
public class ExplanationQualityEvaluator {

  private final ChatModelExecutor model;
  private final GarminChatPromptFactory prompts;
  private final ObjectMapper json;

  public ExplanationQualityEvaluator(
      @Qualifier("explanationModelExecutor") ChatModelExecutor model,
      GarminChatPromptFactory prompts, ObjectMapper json) {
    this.model = model;
    this.prompts = prompts;
    this.json = json;
  }

  public EvaluationResponse evaluate(String question, String answer, QueryEvidence evidence,
      ChatExecutionContext context) {
    context.check();
    var prompt = prompts.explanationEvaluation(question, answer, evidence);
    if (!model.fits(prompt)) {
      return new EvaluationResponse(Evaluation.FAIL, "Evaluation prompt exceeds the model budget.");
    }
    var result = model.call(prompt, context);
    if (result.toolCall() || result.truncated() || result.text() == null) {
      return new EvaluationResponse(Evaluation.FAIL, "Evaluator response was incomplete.");
    }
    try {
      JsonNode root = json.readTree(result.text());
      if (!root.isObject() || root.size() != 2
          || !root.path("evaluation").isTextual() || !root.path("feedback").isTextual()) {
        return new EvaluationResponse(Evaluation.FAIL, "Evaluator returned an invalid verdict.");
      }
      var evaluation = Evaluation.valueOf(root.path("evaluation").asText());
      var feedback = root.path("feedback").asText().strip();
      if (feedback.length() > 500) {
        return new EvaluationResponse(Evaluation.FAIL, "Evaluator feedback was too long.");
      }
      if (evaluation == Evaluation.NEEDS_IMPROVEMENT && feedback.isBlank()) {
        return new EvaluationResponse(Evaluation.FAIL, "Evaluator omitted revision feedback.");
      }
      return new EvaluationResponse(evaluation, feedback);
    } catch (Exception malformed) {
      // Fail closed: a malformed JSON verdict is never equivalent to PASS.
      return new EvaluationResponse(Evaluation.FAIL, "Evaluator did not return valid structured JSON.");
    }
  }

  public enum Evaluation {
    PASS, NEEDS_IMPROVEMENT, FAIL
  }

  /** Matches the Spring AI Evaluator-Optimizer evaluation response contract. */
  public record EvaluationResponse(Evaluation evaluation, String feedback) {}
}
