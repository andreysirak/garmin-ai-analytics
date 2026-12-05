package com.garmin.analytics.chat.ai.explanation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.garmin.analytics.chat.ai.AnalysisStages;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** One bounded LLM evaluator-optimizer cycle, backed by verified structured evidence. */
@Component
public class EvaluatorOptimizer {

  private static final Logger log = LoggerFactory.getLogger(EvaluatorOptimizer.class);
  private final ChatModelExecutor model;
  private final GarminChatPromptFactory prompts;
  private final ObjectMapper json;
  private final EvidenceExplainer generator;

  public EvaluatorOptimizer(
      @Qualifier("explanationModelExecutor") ChatModelExecutor model,
      GarminChatPromptFactory prompts, ObjectMapper json, EvidenceExplainer generator) {
    this.model = model;
    this.prompts = prompts;
    this.json = json;
    this.generator = generator;
  }

  public ReviewedExplanation evaluateAndRevise(AnalysisStages.Generated generated) {
    var verified = generated.verified();
    return evaluateAndRevise(verified.request().question(), verified.evidence(),
        generated.candidate(), verified.request().execution());
  }

  public ReviewedExplanation evaluateAndRevise(String question, QueryEvidence evidence,
      Candidate candidate, ChatExecutionContext context) {
    var first = evaluate(question, evidence, candidate, context, 1);
    if (first.verdict() != Verdict.NEEDS_IMPROVEMENT) {
      log.info("chat_explanation_revision outcome=SKIPPED verdict={}", first.verdict());
      return result(evidence, candidate, first.verdict());
    }
    // Exactly one revision. Never allow the judge to change the verified evidence.
    long revisionStarted = System.nanoTime();
    log.info("chat_explanation_revision outcome=START");
    var revision = generator.generate(question, evidence, first.feedback(), context);
    if (revision.isEmpty()) {
      log.info("chat_explanation_revision outcome=CONTEXT_LIMIT elapsed_ms={}",
          (System.nanoTime() - revisionStarted) / 1_000_000);
      return result(evidence, candidate, Verdict.FAIL);
    }
    log.info("chat_explanation_revision outcome=COMPLETE elapsed_ms={}",
        (System.nanoTime() - revisionStarted) / 1_000_000);
    var revised = revision.get();
    return result(evidence, revised, evaluate(question, evidence, revised, context, 2).verdict());
  }

  private Evaluation evaluate(String question, QueryEvidence evidence, Candidate candidate,
      ChatExecutionContext context, int attempt) {
    context.check();
    long started = System.nanoTime();
    log.info("chat_explanation_evaluation attempt={} outcome=START", attempt);
    if (candidate.toolCall() || candidate.truncated() || candidate.text() == null
        || candidate.text().isBlank()) {
      log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=invalid_candidate", attempt);
      return new Evaluation(Verdict.FAIL, "");
    }
    var prompt = prompts.explanationEvaluation(question, candidate.text(), evidence);
    if (!model.fits(prompt)) {
      log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=context_limit", attempt);
      return new Evaluation(Verdict.FAIL, "");
    }
    var response = model.call(prompt, context);
    if (response.toolCall() || response.truncated() || response.text() == null) {
      log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=invalid_response", attempt);
      return new Evaluation(Verdict.FAIL, "");
    }
    try {
      var root = json.readTree(response.text());
      if (root == null || !root.isObject() || root.size() != 2
          || !root.path("evaluation").isTextual() || !root.path("feedback").isTextual()) {
        log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=invalid_schema", attempt);
        return new Evaluation(Verdict.FAIL, "");
      }
      var verdict = Verdict.valueOf(root.path("evaluation").asText());
      var feedback = root.path("feedback").asText().strip();
      if (feedback.length() > 500
          || (verdict == Verdict.NEEDS_IMPROVEMENT && feedback.isBlank())) {
        log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=invalid_feedback", attempt);
        return new Evaluation(Verdict.FAIL, "");
      }
      log.info("chat_explanation_evaluation attempt={} outcome={} elapsed_ms={}",
          attempt, verdict, (System.nanoTime() - started) / 1_000_000);
      return new Evaluation(verdict, feedback);
    } catch (Exception malformed) {
      log.info("chat_explanation_evaluation attempt={} outcome=FAIL reason=invalid_json", attempt);
      return new Evaluation(Verdict.FAIL, "");
    }
  }

  private static ReviewedExplanation result(QueryEvidence evidence, Candidate candidate, Verdict verdict) {
    return new ReviewedExplanation(evidence, verdict,
        verdict == Verdict.PASS ? candidate.text().strip() : null);
  }

  public enum Verdict { PASS, NEEDS_IMPROVEMENT, FAIL }

  private record Evaluation(Verdict verdict, String feedback) {}

  /** Complete evaluation result with verified evidence required by completion. */
  public record ReviewedExplanation(QueryEvidence evidence, Verdict evaluation, String verifiedText) {}
}
