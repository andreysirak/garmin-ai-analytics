package com.garmin.analytics.chat.ai.explanation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** Qualitative judge. Its verdict can never bypass deterministic evidence validation. */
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
      return fail("Evaluation prompt exceeds model budget.");
    }
    var result = model.call(prompt, context);
    if (result.toolCall() || result.truncated() || result.text() == null) {
      return fail("Evaluator response is incomplete.");
    }
    try {
      var root = json.readTree(result.text());
      if (root == null || !root.isObject() || root.size() != 2
          || !root.path("evaluation").isTextual() || !root.path("feedback").isTextual()) {
        return fail("Invalid evaluator verdict.");
      }
      var evaluation = Evaluation.valueOf(root.path("evaluation").asText());
      var feedback = root.path("feedback").asText().strip();
      if (feedback.length() > 500
          || (evaluation == Evaluation.NEEDS_IMPROVEMENT && feedback.isBlank())) {
        return fail("Invalid evaluator feedback.");
      }
      return new EvaluationResponse(evaluation, feedback);
    } catch (Exception invalid) {
      return fail("Malformed evaluator JSON.");
    }
  }

  private static EvaluationResponse fail(String reason) {
    return new EvaluationResponse(Evaluation.FAIL, reason);
  }

  public enum Evaluation { PASS, NEEDS_IMPROVEMENT, FAIL }

  public record EvaluationResponse(Evaluation evaluation, String feedback) {}
}
